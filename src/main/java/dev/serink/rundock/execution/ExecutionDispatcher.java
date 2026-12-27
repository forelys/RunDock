package dev.serink.rundock.execution;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import dev.serink.rundock.execution.ExecutionStore.Execution;
import dev.serink.rundock.runtime.TestRunner.Scenario;

@Component
@Profile("mysql")
public final class ExecutionDispatcher {
    public static final class Conflict extends RuntimeException {}
    public static final class Full extends RuntimeException {}
    private final ExecutionStore store;
    private final java.util.concurrent.ScheduledThreadPoolExecutor timers =
            new java.util.concurrent.ScheduledThreadPoolExecutor(2);
    private final java.util.concurrent.ExecutorService stops = Executors.newVirtualThreadPerTaskExecutor();
    private static final int WORKERS = 2;
    private static final int LIMIT = 6;
    private final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(WORKERS);
    private final java.util.concurrent.atomic.AtomicInteger busy = new java.util.concurrent.atomic.AtomicInteger();
    // 在写入 QUEUED 之前准入，包含运行中与排队中的任务。
    private final Semaphore capacity = new Semaphore(LIMIT);

    public record Usage(int workerLimit, int busyWorkers, int admissionLimit, int admitted) {}
    public Usage usage() { return new Usage(WORKERS, busy.get(), LIMIT, LIMIT - capacity.availablePermits()); }

    ExecutionDispatcher(ExecutionStore store) {
        this.store = store;
        timers.setRemoveOnCancelPolicy(true);
    }

    public Execution cancel(ExecutionTarget workspace, UUID id, UUID run, boolean timeout) {
        boolean won = store.requestStop(id, run, timeout);
        var result = store.byRun(id, run);
        if (won && result != null && result.stopping()) {
            // 只有赢得数据库竞争的停止请求可以销毁容器。最终确认由执行线程完成。
            stops.execute(() -> {
                try {
                    workspace.requestStop();
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger(ExecutionDispatcher.class).warn("Stop signal uncertain {}", run);
                }
            });
        }
        return result;
    }

    public List<Execution> history(UUID id) { return store.history(id); }

    private Execution replay(UUID id, String key, Scenario scenario, Integer version) {
        var found = store.find(id, key);
        if (found != null && (found.scenario() != scenario || !java.util.Objects.equals(found.sourceVersion(), version)))
            throw new Conflict();
        return found;
    }

    // 只串行化短暂的准入步骤。工作线程完成、查询历史均不需要此锁。
    public Execution submit(UUID id, ExecutionTarget workspace, String key, Scenario scenario) {
        return submit(id, workspace, key, scenario, null);
    }

    public synchronized Execution submit(UUID id, ExecutionTarget workspace, String key, Scenario scenario, Integer version) {
        if (workers.isShutdown()) throw new Full();
        var previous = replay(id, key, scenario, version);
        if (previous != null) return previous;
        workspace.requireIdle();
        if (!capacity.tryAcquire()) throw new Full();
        boolean scheduled = false;
        try {
            Execution entry;
            try {
                entry = workspace.enqueue(store, key, scenario, version);
            } catch (DuplicateKeyException duplicate) {
                var existing = replay(id, key, scenario, version);
                if (existing == null) throw duplicate;
                return existing;
            }
            workers.execute(() -> {
                busy.incrementAndGet();
                try {
                    dispatch(workspace, entry);
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger(ExecutionDispatcher.class).warn("Run {} needs review: {}",
                            entry.runId(), failure.getClass().getSimpleName());
                } finally {
                    busy.decrementAndGet();
                    capacity.release();
                }
            });
            scheduled = true;
            return entry;
        } finally {
            if (!scheduled) capacity.release();
        }
    }

    public boolean dispatch(ExecutionTarget workspace, Execution entry) {
        boolean claimed;
        try {
            claimed = store.claim(entry.runId());
        } catch (RuntimeException unknown) {
            workspace.abandonReservation(entry.runId());
            throw unknown;
        }
        if (!claimed) {
            if (store.byRun(entry.workspaceId(), entry.runId()).state() == ExecutionStore.State.CANCELLED)
                workspace.abandonReservation(entry.runId());
            return false;
        }
        long remaining = workspace.remainingMillis();
        var deadline = remaining == 0 ? null : timers.schedule(
                () -> cancel(workspace, entry.workspaceId(), entry.runId(), true),
                Math.min(30000, remaining), java.util.concurrent.TimeUnit.MILLISECONDS);
        try {
            workspace.runClaimed(store, entry);
        } finally {
            if (deadline != null) deadline.cancel(false);
        }
        return true;
    }

    @PreDestroy
    synchronized void stop() {
        workers.close();
        timers.close();
        stops.close();
    }
}
