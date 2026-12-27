package dev.serink.rundock.workspace;

import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.runtime.DockerTestRunner;
import dev.serink.rundock.runtime.TestRunner;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.InstantSource;
import java.util.List;
import java.util.UUID;

/** ResourceJournal 串行准入。只有后台 Docker 创建在锁外执行。 */
final class WarmPool {
    record Slot(UUID resource, UUID attempt, String cid, boolean project, String phase, long expires) {}
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final DockerTestRunner docker;
    private final InstantSource clock;
    private final int python, project;
    private Slot building;

    WarmPool(JdbcTemplate db, DockerTestRunner docker, InstantSource clock, int python, int project) {
        this.db = db;
        this.docker = docker;
        this.clock = clock;
        this.python = python;
        this.project = project;
        tx = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
    }

    boolean enabled() { return python + project > 0; }

    List<Slot> outstanding() {
        return db.query("""
                SELECT * FROM rundock_warm WHERE phase IN ('WARMING','STOCK','DRAINING')
                ORDER BY expires_ms,resource_id
                """, (rs,n) -> new Slot(UUID.fromString(rs.getString("resource_id")),
                UUID.fromString(rs.getString("attempt_id")),rs.getString("container_id"),
                rs.getBoolean("project"),rs.getString("phase"),rs.getLong("expires_ms")));
    }

    Slot reserve() {
        if (building != null) return null;
        var rows = outstanding();
        long projects = rows.stream().filter(Slot::project).count();
        boolean needProject = projects < project;
        if (!needProject && rows.size() - projects >= python) return null;
        var slot = new Slot(UUID.randomUUID(), UUID.randomUUID(), null, needProject, "WARMING",
                clock.instant().plusSeconds(180).toEpochMilli());
        db.update("""
                INSERT INTO rundock_warm(resource_id,attempt_id,project,phase,expires_ms)
                VALUES(?,?,?,'WARMING',?)
                """,slot.resource.toString(),slot.attempt.toString(),slot.project,slot.expires);
        building = slot;
        return slot;
    }

    void finish(Slot slot, String cid) {
        try {
            if (cid != null) {
                db.update("""
                        UPDATE rundock_warm SET phase='STOCK',container_id=?
                        WHERE resource_id=? AND phase='WARMING'
                        """,cid,slot.resource.toString());
            }
        } finally {
            building = null;
        }
    }

    Slot claim(UUID id, Workspace.Mode mode, Exercise exercise) {
        return claim(id,mode,exercise,null);
    }

    Slot claim(UUID id, Workspace.Mode mode, Exercise exercise, String owner) {
        if (!enabled()) return null;
        for (var slot : outstanding()) {
            if (!slot.phase.equals("STOCK") || slot.project != (exercise == Exercise.ORDER_PROJECT)
                    || clock.millis() >= slot.expires) continue;
            if (!docker.matchesWarm(slot.resource,slot.attempt,slot.cid,slot.project)) {
                drain(slot);
                continue;
            }
            var start = clock.instant();
            if (start.toEpochMilli() >= slot.expires) continue;
            // 事务提交后，库存退出计数，工作区以同一批次接管这一份配额。
            boolean claimed = Boolean.TRUE.equals(tx.execute(status -> {
                int changed = db.update("""
                        UPDATE rundock_warm SET phase='TRANSFERRED'
                        WHERE resource_id=? AND phase='STOCK' AND attempt_id=? AND expires_ms>?
                        """,slot.resource.toString(),slot.attempt.toString(),clock.millis());
                if (changed == 0) return false;
                db.update("""
                        INSERT INTO rundock_workspace(workspace_id,attempt_id,container_id,mode_name,exercise,phase,expires_ms,maximum_ms)
                        VALUES(?,?,?,?,?,'CLAIMING',?,?)
                        """,id.toString(),slot.attempt.toString(),slot.cid,mode.name(),exercise.name(),
                        start.plusSeconds(60).toEpochMilli(),start.plusSeconds(240).toEpochMilli());
                WorkspaceAccess.bind(db,id,owner);
                return true;
            }));
            if (claimed) return slot;
        }
        return null;
    }

    void reconcile(boolean inspect, boolean closing) {
        int keptProject = 0, keptPython = 0;
        for (var slot : outstanding()) {
            if (building != null && building.resource.equals(slot.resource)) continue;
            try {
                if (!closing && slot.phase.equals("STOCK") && clock.millis() < slot.expires
                        && (slot.project ? keptProject < project : keptPython < python)
                        && (!inspect || docker.matchesWarm(slot.resource,slot.attempt,slot.cid,slot.project))) {
                    if (slot.project) keptProject++; else keptPython++;
                    continue;
                }
                drain(slot);
            } catch (TestRunner.Unavailable e) {
                LoggerFactory.getLogger(WarmPool.class).warn("Warm resource {} pending: {}",slot.resource,e.getMessage());
            }
        }
    }

    private void drain(Slot slot) {
        if (db.update("""
                UPDATE rundock_warm SET phase='DRAINING' WHERE resource_id=? AND phase IN ('WARMING','STOCK','DRAINING')
                """,slot.resource.toString()) != 1) return;
        String cid = docker.locate(slot.resource,slot.attempt);
        if (!cid.isEmpty()) {
            if (slot.cid != null && !cid.equals(slot.cid)) throw new TestRunner.Unavailable("Warm identity mismatch");
            // 创建回包丢失时，首次找回的完整 ID 也必须跨删除失败持久化。
            if (slot.cid == null && db.update("""
                    UPDATE rundock_warm SET container_id=?
                    WHERE resource_id=? AND attempt_id=? AND phase='DRAINING' AND container_id IS NULL
                    """,cid,slot.resource.toString(),slot.attempt.toString()) != 1)
                throw new TestRunner.Unavailable("Warm resource ownership changed");
            docker.removeOwned(slot.resource,slot.attempt,cid);
        }
        db.update("UPDATE rundock_warm SET phase='RELEASED' WHERE resource_id=? AND phase='DRAINING'",
                slot.resource.toString());
    }
}
