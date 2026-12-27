package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.execution.ExecutionTarget;
import dev.serink.rundock.revision.RevisionStore;
import dev.serink.rundock.runtime.TestRunner;

import java.time.Instant;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.serink.rundock.runtime.TestRunner.Report;
import dev.serink.rundock.runtime.TestRunner.Scenario;

final class Workspace implements ExecutionTarget {
    record Run(UUID runId, String requestId, Scenario scenario, int exitCode, Report report) {}

    static final class Released extends RuntimeException {}
    enum Mode { MULTI, ONCE }
    enum State { READY, QUEUED, RUNNING, EXPIRED, CLEANING, RELEASED }
    static final class Busy extends RuntimeException {}
    record Status(Mode mode, State state, Instant expiresAt, Instant maxUntil, long version) {
        boolean due(Instant now) {
            return state == State.READY && !now.isBefore(expiresAt);
        }
    }

    private final InstantSource clock;
    private final Mode mode;
    private final Instant maxUntil;
    private volatile Status current;
    private java.util.function.Consumer<Status> persist = ignored -> {};
    private UUID reservedRun;
    private long queuedAt;
    private Runnable afterCleanup = () -> {};

    @Override
    public long remainingMillis() {
        return Math.max(0, java.time.Duration.between(clock.instant(), maxUntil).toMillis());
    }

    @Override
    public void requestStop() {
        runner.requestStop(id);
    }

    static final class RequestConflict extends RuntimeException {}

    private final UUID id;
    private final TestRunner runner;
    private final Map<String, Run> runs = new LinkedHashMap<>();

    Workspace(UUID id, TestRunner runner) {
        this(id, runner, Mode.MULTI, InstantSource.system());
    }

    Workspace(UUID id, TestRunner runner, Mode mode, InstantSource clock) {
        this.id = id;
        this.runner = runner;
        this.mode = mode;
        this.clock = clock;
        maxUntil = clock.instant().plusSeconds(240);
        runner.open(id);
        ready();
    }

    Workspace(UUID id, TestRunner runner, InstantSource clock, Status restored,
              java.util.function.Consumer<Status> persist) {
        this.id = id;
        this.runner = runner;
        this.mode = restored.mode();
        this.clock = clock;
        this.maxUntil = restored.maxUntil();
        this.current = restored;
        this.persist = persist;
    }

    private void ready() {
        Instant idle = clock.instant().plusSeconds(60);
        transition(State.READY, idle.isBefore(maxUntil) ? idle : maxUntil);
    }

    private void transition(State state, Instant expiresAt) {
        var next = new Status(mode, state, expiresAt, maxUntil, current == null ? 1 : current.version() + 1);
        if (state == State.CLEANING) current = next;
        persist.accept(next);
        current = next;
    }

    // 查询只读不可变快照，不等待执行或远程清理。过期判断不依赖扫描周期。
    Status status() {
        Status s = current;
        return s.due(clock.instant())
                ? new Status(mode, State.EXPIRED, s.expiresAt(), maxUntil, s.version()) : s;
    }

    synchronized Status renew() {
        if (current.state() == State.QUEUED) throw new Busy();
        if (status().state() != State.READY) throw new Released();
        if (mode == Mode.ONCE) throw new SingleUse();
        ready();
        return current;
    }

    static final class SingleUse extends RuntimeException {}

    @Override
    public void requireIdle() {
        State state = status().state();
        if (state == State.RUNNING || state == State.QUEUED) throw new Busy();
        if (state != State.READY) throw new Released();
    }

    synchronized RevisionStore.Source edit(RevisionStore versions, WorkspaceService.ProjectPatch body) {
        requireIdle();
        int previous = versions.read(id).version();
        var source = versions.edit(id, body.requestId(), body.baseVersion(), body.edits());
        if (source.version() > previous) ready();
        return source;
    }

    synchronized RevisionStore.Source patch(RevisionStore versions, String key, int base, String expression) {
        requireIdle();
        int previous = versions.read(id).version();
        var source = versions.apply(id, key, base, expression);
        if (source.version() > previous) ready();
        return source;
    }

    synchronized RevisionStore.Source freeze(RevisionStore versions, int version) {
        requireIdle();
        return versions.freeze(id, version);
    }

    void reap(Status observed) {
        if (observed.state() != State.CLEANING && !observed.due(clock.instant())
                && observed.state() != State.EXPIRED) return;
        synchronized (this) {
            if (observed.version() != current.version()) return;
            if (current.state() == State.CLEANING || current.due(clock.instant())) release();
        }
    }

    synchronized void release() {
        if (current.state() == State.QUEUED) throw new Busy();
        // 清理结果未知时仍然拒绝新执行，但允许重试清理。
        if (current.state() == State.RELEASED) return;
        transition(State.CLEANING, null);
        runner.release(id);
        afterCleanup.run();
        afterCleanup = () -> {};
        transition(State.RELEASED, null);
    }

    // 同区提交串行。锁顺序为工作区 → runs，执行器运行期间不持有记录锁。
    synchronized Run submit(String requestId, Scenario scenario) {
        if (mode == Mode.MULTI && status().state() != State.READY) throw new Released();
        Run previous;
        synchronized (runs) {
            previous = runs.get(requestId);
        }
        if (previous != null) {
            if (previous.scenario() != scenario) {
                throw new RequestConflict();
            }
            return previous;
        }

        if (status().state() != State.READY) throw new Released();
        Instant priorDeadline = current.expiresAt();
        transition(State.RUNNING, null);
        Run result;
        try {
            result = execute(requestId, scenario);
        } catch (RuntimeException executionError) {
            if (mode == Mode.ONCE) {
                try {
                    release();
                } catch (RuntimeException cleanupError) {
                    executionError.addSuppressed(cleanupError);
                }
            } else {
                transition(State.READY, priorDeadline);
            }
            throw executionError;
        }
        if (mode == Mode.ONCE || !clock.instant().isBefore(maxUntil)) release();
        else ready();
        return result;
    }

    synchronized ExecutionStore.Execution enqueue(ExecutionStore store, String key, Scenario scenario) {
        return enqueue(store, key, scenario, null);
    }

    @Override
    public synchronized ExecutionStore.Execution enqueue(ExecutionStore store, String key, Scenario scenario, Integer version) {
        if (status().state() != State.READY) throw new Released();
        if (version != null) new RevisionStore(store.database()).requireCurrent(id, version);
        var entry = store.insert(id, key, scenario, version);
        reservedRun = entry.runId();
        transition(State.QUEUED, null);
        queuedAt = System.nanoTime();
        return entry;
    }

    @Override
    public synchronized void runClaimed(ExecutionStore store, ExecutionStore.Execution entry) {
        if (current.state() != State.QUEUED || !entry.runId().equals(reservedRun)
                || !id.equals(entry.workspaceId())) throw new IllegalStateException("No matching reservation");
        reservedRun = null;
        long queueUs = (System.nanoTime() - queuedAt) / 1000;
        transition(State.RUNNING, null);
        boolean confirmed = false;
        try {
            if (store.byRun(id, entry.runId()).stopping()) return;
            if (!clock.instant().isBefore(maxUntil)) {
                store.complete(entry.runId(), ExecutionStore.State.EXPIRED, null, null);
                return;
            }
            Run run;
            try {
                if (entry.scenario() == Scenario.PUBLIC_V1) {
                    var code = new RevisionStore(store.database()).requireCurrent(id, entry.sourceVersion()).publicProgram();
                    long started = System.nanoTime();
                    var report = runner.testSource(code);
                    run = new Run(entry.runId(),entry.requestId(),entry.scenario(),0,
                            report.timed(queueUs,(System.nanoTime()-started)/1000));
                } else run = invoke(entry.runId(), entry.requestId(), entry.scenario());
            } catch (RuntimeException failure) {
                store.complete(entry.runId(), ExecutionStore.State.UNKNOWN, null, null);
                throw failure;
            }
            confirmed = store.complete(run.runId(), ExecutionStore.State.FINISHED, run.exitCode(), run.report());
        } finally {
            if (confirmed && mode == Mode.MULTI && clock.instant().isBefore(maxUntil)) ready();
            else {
                afterCleanup = () -> store.confirmStop(entry.runId());
                release();
            }
        }
    }

    @Override
    public synchronized void abandonReservation(UUID runId) {
        if (current.state() == State.QUEUED && runId.equals(reservedRun)) {
            reservedRun = null;
            transition(State.CLEANING, null);
            release();
        }
    }

    private Run invoke(UUID runId, String requestId, Scenario scenario) {
        try {
            Report report = runner.execute(id, scenario);
            return new Run(runId, requestId, scenario, 0, report);
        } catch (TestRunner.SampleExited exit) {
            return new Run(runId, requestId, scenario, 7, null);
        }
    }

    private Run execute(String requestId, Scenario scenario) {
        Run run = invoke(UUID.randomUUID(), requestId, scenario);
        // 断言失败也是一次完整的测试，重试时同样返回已保存的报告。
        synchronized (runs) {
            runs.put(requestId, run);
        }
        return run;
    }

    List<Run> history() {
        synchronized (runs) {
            return List.copyOf(runs.values());
        }
    }
}
