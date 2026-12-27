package dev.serink.rundock.workspace;

import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.revision.RevisionStore;
import dev.serink.rundock.runtime.DockerTestRunner;
import dev.serink.rundock.runtime.TestRunner;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.UUID;

import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import static dev.serink.rundock.workspace.Workspace.*;

/** 单控制器持有独立库。恢复前必须确认旧控制器已退出。 */
@Component
@Profile("mysql & docker")
final class ResourceJournal {
    private static final int MAX_ENVIRONMENTS = 4;
    static final class Full extends RuntimeException {
        Full() { super("Environment capacity exhausted"); }
    }
    record Inventory(int limit, int occupied, long creating, long ready, long queued, long running, long cleaning) {}

    Inventory inventory() {
        var rows = outstanding();
        return new Inventory(MAX_ENVIRONMENTS, rows.size(),
                rows.stream().filter(r -> r.phase.equals("CREATING")).count(),
                rows.stream().filter(r -> r.phase.equals("READY")).count(),
                rows.stream().filter(r -> r.phase.equals("QUEUED")).count(),
                rows.stream().filter(r -> r.phase.equals("RUNNING")).count(),
                rows.stream().filter(r -> r.phase.equals("CLEANING")).count());
    }
    private final JdbcTemplate db;
    private final ExecutionStore store;
    private final DockerTestRunner docker;
    private final InstantSource clock;
    RevisionStore revisions() { return new RevisionStore(store.database()); }

    ResourceJournal(ExecutionStore store, DockerTestRunner docker, InstantSource clock) {
        this.db = store.database();
        this.store = store;
        this.docker = docker;
        this.clock = clock;
    }

    private record Resource(UUID id, UUID attempt, String cid, Mode mode,
                            String phase, Instant expires, Instant maximum) {}

    synchronized UUID intent(UUID id, Mode mode) { return intent(id, mode, Exercise.ALLOCATION); }

    private synchronized UUID intent(UUID id, Mode mode, Exercise exercise) {
        // 未确认删除的行始终占位，不依赖易漂移的内存加减计数。
        if (inventory().occupied() >= MAX_ENVIRONMENTS) throw new Full();
        UUID attempt = UUID.randomUUID();
        Instant start = clock.instant();
        db.update("""
                INSERT INTO rundock_workspace(workspace_id,attempt_id,mode_name,exercise,phase,expires_ms,maximum_ms)
                VALUES(?,?,?,?,'CREATING',?,?)
                """, id.toString(), attempt.toString(), mode.name(), exercise.name(), start.plusSeconds(60).toEpochMilli(),
                start.plusSeconds(240).toEpochMilli());
        return attempt;
    }

    synchronized void create(Map<UUID, Workspace> active, UUID id, Mode mode) {
        create(active, id, mode, Exercise.ALLOCATION);
    }

    synchronized void create(Map<UUID, Workspace> active, UUID id, Mode mode, Exercise exercise) {
        UUID attempt = intent(id, mode, exercise);
        String cid = exercise == Exercise.ORDER_PROJECT
                ? docker.createProject(id, attempt) : docker.createOwned(id, attempt);
        var row = outstanding().stream().filter(r -> r.id.equals(id)).findFirst().orElseThrow();
        Instant idle = clock.instant().plusSeconds(60);
        attach(active, row, cid, idle.isBefore(row.maximum) ? idle : row.maximum);
    }

    private java.util.List<Resource> outstanding() {
        return db.query("SELECT * FROM rundock_workspace WHERE phase <> 'RELEASED'", (rs, n) ->
                new Resource(UUID.fromString(rs.getString("workspace_id")), UUID.fromString(rs.getString("attempt_id")),
                        rs.getString("container_id"), Mode.valueOf(rs.getString("mode_name")), rs.getString("phase"),
                        Instant.ofEpochMilli(rs.getLong("expires_ms")), Instant.ofEpochMilli(rs.getLong("maximum_ms"))));
    }

    private void save(Resource r, String cid, String phase, Instant expiry) {
        int changed = db.update("""
                UPDATE rundock_workspace SET container_id=?,phase=?,expires_ms=?
                WHERE workspace_id=? AND attempt_id=? AND phase <> 'RELEASED'
                """, cid, phase, expiry == null ? null : expiry.toEpochMilli(),
                r.id.toString(), r.attempt.toString());
        if (changed != 1) throw new IllegalStateException("Lost workspace ownership");
    }

    private void attach(Map<UUID, Workspace> active, Resource r, String cid, Instant expiry) {
        var runner = new TestRunner() {
            public Report execute(UUID id, Scenario scenario) { return docker.executeIn(cid, scenario); }
            public Report testSource(String code) { return docker.publicTest(cid, code); }
            public void requestStop(UUID id) { docker.stopOwned(cid); }
            public void release(UUID id) { docker.removeOwned(id, r.attempt, cid); }
        };
        save(r, cid, "READY", expiry);
        var status = new Status(r.mode, State.READY, expiry, r.maximum, 1);
        active.put(r.id, new Workspace(r.id, runner, clock, status,
                s -> save(r, cid, s.state().name(), s.expiresAt())));
    }

    synchronized void reconcile(Map<UUID, Workspace> active) {
        for (Resource r : outstanding()) {
            if (active.containsKey(r.id)) continue;
            try {
                reconcileOne(active, r);
            } catch (TestRunner.Unavailable uncertain) {
                LoggerFactory.getLogger(ResourceJournal.class).warn("Workspace {} pending: {}", r.id, uncertain.getMessage());
            }
        }
    }

    private void reconcileOne(Map<UUID, Workspace> active, Resource r) {
        String cid = docker.locate(r.id, r.attempt);
        if (!cid.isEmpty() && r.cid != null && !cid.equals(r.cid)) {
            throw new TestRunner.Unavailable("Container identity mismatch");
        }
        var history = store.history(r.id);
        boolean reusable = (r.phase.equals("CREATING") || r.phase.equals("READY"))
                && history.stream().noneMatch(ExecutionStore.Execution::pending)
                && (r.mode != Mode.ONCE || history.isEmpty())
                && clock.instant().isBefore(r.expires) && clock.instant().isBefore(r.maximum);
        if (!cid.isEmpty() && reusable && docker.running(cid) && clock.instant().isBefore(r.expires)) {
            attach(active, r, cid, r.expires);
            return;
        }
        String target = cid.isEmpty() ? r.cid : cid;
        save(r, target, "CLEANING", null);
        if (!cid.isEmpty()) docker.removeOwned(r.id, r.attempt, cid);
        // 先确认资源消失，再处理未决结果。已有报告永不覆盖。
        db.update("""
                UPDATE rundock_execution SET state='UNKNOWN'
                WHERE workspace_id=? AND state IN ('QUEUED','RUNNING')
                """, r.id.toString());
        history.stream().filter(ExecutionStore.Execution::stopping).forEach(e -> store.confirmStop(e.runId()));
        save(r, target, "RELEASED", null);
    }
}
