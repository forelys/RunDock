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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
    record Inventory(int limit, int occupied, long creating, long ready, long queued, long running, long cleaning,
                     long warming, long stock, long claiming, long refills, long refillErrors, long refillUs) {}

    private long refills, refillErrors, refillUs;

    synchronized Inventory inventory() {
        var rows = outstanding();
        var warm = pool.outstanding();
        return new Inventory(MAX_ENVIRONMENTS, rows.size() + warm.size(),
                rows.stream().filter(r -> r.phase.equals("CREATING")).count(),
                rows.stream().filter(r -> r.phase.equals("READY")).count(),
                rows.stream().filter(r -> r.phase.equals("QUEUED")).count(),
                rows.stream().filter(r -> r.phase.equals("RUNNING") || r.phase.equals("JUDGING")).count(),
                rows.stream().filter(r -> r.phase.equals("CLEANING")).count()
                        + warm.stream().filter(r -> r.phase().equals("DRAINING")).count(),
                warm.stream().filter(r -> r.phase().equals("WARMING")).count(),
                warm.stream().filter(r -> r.phase().equals("STOCK")).count(),
                rows.stream().filter(r -> r.phase.equals("CLAIMING")).count(),refills,refillErrors,refillUs);
    }
    private final TransactionTemplate tx;
    private final WarmPool pool;
    private ScheduledExecutorService worker;
    private final JdbcTemplate db;
    private final ExecutionStore store;
    private final DockerTestRunner docker;
    private final InstantSource clock;
    RevisionStore revisions() { return new RevisionStore(store.database()); }

    ResourceJournal(ExecutionStore store, DockerTestRunner docker, InstantSource clock) {
        this(store,docker,clock,0,0);
    }

    @Autowired
    ResourceJournal(ExecutionStore store, DockerTestRunner docker, InstantSource clock,
                    @Value("${rundock.warm.python:0}") int python,
                    @Value("${rundock.warm.project:0}") int project) {
        if (python < 0 || project < 0 || (long) python + project >= MAX_ENVIRONMENTS)
            throw new IllegalArgumentException("Warm targets must leave at least one cold slot");
        this.db = store.database();
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        this.pool = new WarmPool(db,docker,clock,python,project);
        this.store = store;
        this.docker = docker;
        this.clock = clock;
    }

    void startPool() {
        if (!pool.enabled() || worker != null) return;
        worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("rundock-refill").factory());
        worker.scheduleWithFixedDelay(() -> {
            try { refill(); }
            catch (RuntimeException e) {
                LoggerFactory.getLogger(ResourceJournal.class).warn("Warm refill pending: {}",e.getMessage());
            }
        },0,2,TimeUnit.SECONDS);
    }

    @jakarta.annotation.PreDestroy
    void closePool() {
        if (worker == null) return;
        worker.close();
        synchronized (this) { pool.reconcile(false,true); }
    }

    void refill() {
        WarmPool.Slot slot;
        synchronized (this) {
            pool.reconcile(false,false);
            if (inventory().occupied() >= MAX_ENVIRONMENTS) return;
            slot = pool.reserve();
            if (slot == null) return;
        }
        String cid = null;
        long start = System.nanoTime();
        try {
            cid = docker.createWarm(slot.resource(),slot.attempt(),slot.project());
        } finally {
            long elapsedUs = (System.nanoTime()-start)/1000;
            synchronized (this) {
                refillUs += elapsedUs;
                if (cid == null) refillErrors++; else refills++;
                pool.finish(slot,cid);
            }
        }
    }

    private record Resource(UUID id, UUID physical, UUID attempt, String cid, Mode mode,
                            String phase, Instant expires, Instant maximum) {}

    synchronized UUID intent(UUID id, Mode mode) { return intent(id, mode, Exercise.ALLOCATION, null, "CREATING"); }

    private synchronized UUID intent(UUID id, Mode mode, Exercise exercise, String owner, String phase) {
        // 未确认删除的行始终占位，不依赖易漂移的内存加减计数。
        if (inventory().occupied() >= MAX_ENVIRONMENTS) throw new Full();
        UUID attempt = UUID.randomUUID();
        Instant start = clock.instant();
        tx.executeWithoutResult(status -> {
            db.update("""
                    INSERT INTO rundock_workspace(workspace_id,attempt_id,mode_name,exercise,phase,expires_ms,maximum_ms)
                    VALUES(?,?,?,?,?,?,?)
                    """,id.toString(),attempt.toString(),mode.name(),exercise.name(),phase,
                    start.plusSeconds(60).toEpochMilli(),start.plusSeconds(240).toEpochMilli());
            WorkspaceAccess.bind(db,id,owner);
        });
        return attempt;
    }

    synchronized void create(Map<UUID, Workspace> active, UUID id, Mode mode) {
        create(active, id, mode, Exercise.ALLOCATION);
    }

    synchronized boolean create(Map<UUID, Workspace> active, UUID id, Mode mode, Exercise exercise) {
        return create(active,id,mode,exercise,null);
    }

    boolean create(Map<UUID, Workspace> active, UUID id, Mode mode, Exercise exercise, String owner) {
        return allocate(active,id,mode,exercise,owner,System.nanoTime()).warmHit();
    }

    synchronized WorkspaceService.Created allocate(Map<UUID, Workspace> active, UUID id, Mode mode,
                                                   Exercise exercise, String owner, long requested) {
        long entered = System.nanoTime();
        var hit = pool.claim(id,mode,exercise,owner);
        String cid;
        if (hit != null) {
            cid = hit.cid();
        } else {
            UUID attempt = intent(id,mode,exercise,owner,"CREATING");
            cid = exercise == Exercise.ORDER_PROJECT
                    ? docker.createProject(id,attempt) : docker.createOwned(id,attempt);
        }
        var row = outstanding().stream().filter(r -> r.id.equals(id)).findFirst().orElseThrow();
        Instant idle = clock.instant().plusSeconds(60);
        attach(active, row, cid, idle.isBefore(row.maximum) ? idle : row.maximum);
        return new WorkspaceService.Created(id,hit != null,(entered-requested)/1000,
                (System.nanoTime()-entered)/1000);
    }

    // Internal one-shot judge. JUDGING is never reattached as a user workspace after a crash.
    synchronized TestRunner.ProjectResult judge(String program) {
        UUID id = UUID.randomUUID();
        UUID attempt = intent(id,Mode.ONCE,Exercise.ORDER_PROJECT,null,"JUDGING");
        String cid = docker.createProject(id,attempt);
        var row = outstanding().stream().filter(r -> r.id.equals(id)).findFirst().orElseThrow();
        try {
            save(row,cid,"JUDGING",null);
            return docker.publicTest(cid,program).project();
        } finally {
            save(row,cid,"CLEANING",null);
            docker.removeOwned(id,attempt,cid);
            save(row,cid,"RELEASED",null);
        }
    }

    private java.util.List<Resource> outstanding() {
        return db.query("""
                SELECT w.*,COALESCE(p.resource_id,w.workspace_id) AS physical_id
                FROM rundock_workspace w LEFT JOIN rundock_warm p ON p.attempt_id=w.attempt_id
                WHERE w.phase <> 'RELEASED'
                """, (rs, n) ->
                new Resource(UUID.fromString(rs.getString("workspace_id")), UUID.fromString(rs.getString("physical_id")),
                        UUID.fromString(rs.getString("attempt_id")),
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
            public void release(UUID id) { docker.removeOwned(r.physical, r.attempt, cid); }
        };
        save(r, cid, "READY", expiry);
        var status = new Status(r.mode, State.READY, expiry, r.maximum, 1);
        active.put(r.id, new Workspace(r.id, runner, clock, status,
                s -> save(r, cid, s.state().name(), s.expiresAt())));
    }

    synchronized void reconcile(Map<UUID, Workspace> active) {
        pool.reconcile(true,false);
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
        String cid = docker.locate(r.physical, r.attempt);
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
        if (!cid.isEmpty()) docker.removeOwned(r.physical, r.attempt, cid);
        // 先确认资源消失，再处理未决结果。已有报告永不覆盖。
        db.update("""
                UPDATE rundock_execution SET state='UNKNOWN'
                WHERE workspace_id=? AND state IN ('QUEUED','RUNNING')
                """, r.id.toString());
        history.stream().filter(ExecutionStore.Execution::stopping).forEach(e -> store.confirmStop(e.runId()));
        save(r, target, "RELEASED", null);
    }
}
