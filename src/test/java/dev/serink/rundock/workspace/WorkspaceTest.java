package dev.serink.rundock.workspace;

import dev.serink.rundock.runtime.LocalTestRunner;
import dev.serink.rundock.runtime.TestRunner;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static dev.serink.rundock.runtime.TestRunner.Scenario.BALANCE_LAST;
import static dev.serink.rundock.runtime.TestRunner.Scenario.ROUND_EACH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceTest {
    @Test
    void uncertainCleanupBlocksSubmissionsButAllowsReleaseRetry() {
        var attempts = new AtomicInteger();
        var workspace = new Workspace(UUID.randomUUID(), new TestRunner() {
            public Report execute(UUID id, Scenario scenario) {
                throw new AssertionError("closed workspace executed");
            }

            public void release(UUID id) {
                if (attempts.incrementAndGet() == 1) throw new Unavailable("lost response");
            }
        });
        assertThatThrownBy(workspace::release).isInstanceOf(TestRunner.Unavailable.class);
        assertThatThrownBy(() -> workspace.submit("a", ROUND_EACH)).isInstanceOf(Workspace.Released.class);
        workspace.release();
        workspace.release();
        assertThat(attempts.get()).isEqualTo(2);
    }

    private static final class BlockingRunner implements TestRunner {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public Report execute(UUID workspaceId, Scenario scenario) {
            if (scenario == BALANCE_LAST) {
                entered.countDown();
                try {
                    assertThat(release.await(10, TimeUnit.SECONDS)).as("等待放行 B").isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
            return new LocalTestRunner().execute(workspaceId, scenario);
        }
    }

    @Test
    void historyReturnsWhileAnotherRunIsBlocked() throws Exception {
        var runner = new BlockingRunner();
        var workspace = new Workspace(UUID.randomUUID(), runner);
        var a = workspace.submit("a", ROUND_EACH);
        var reading = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var b = pool.submit(() -> workspace.submit("b", BALANCE_LAST));
            try {
                assertThat(runner.entered.await(3, TimeUnit.SECONDS)).as("B 已进入执行器").isTrue();
                var history = pool.submit(() -> {
                    reading.countDown();
                    return workspace.history();
                });
                assertThat(reading.await(3, TimeUnit.SECONDS)).as("查询线程已启动").isTrue();
                assertThat(history.get(2, TimeUnit.SECONDS)).containsExactly(a);
                assertThat(b.isDone()).isFalse();
            } finally {
                runner.release.countDown();
            }
            var completedB = b.get(3, TimeUnit.SECONDS);
            assertThat(workspace.history()).containsExactly(a, completedB);
        }
    }

    @Test
    void retrySharesResultAndNextRunWaitsForBlockedRun() throws Exception {
        var runner = new BlockingRunner();
        var calls = new AtomicInteger();
        var nextExecution = new CountDownLatch(1);
        var workspace = new Workspace(UUID.randomUUID(), (id, scenario) -> {
            if (calls.incrementAndGet() > 1) {
                nextExecution.countDown();
            }
            return runner.execute(id, scenario);
        });
        var submitting = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var b = pool.submit(() -> workspace.submit("b", BALANCE_LAST));
            Future<Workspace.Run> retry;
            Future<Workspace.Run> c;
            try {
                assertThat(runner.entered.await(3, TimeUnit.SECONDS)).isTrue();
                retry = pool.submit(() -> {
                    submitting.countDown();
                    return workspace.submit("b", BALANCE_LAST);
                });
                c = pool.submit(() -> {
                    submitting.countDown();
                    return workspace.submit("c", ROUND_EACH);
                });
                assertThat(submitting.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(nextExecution.await(300, TimeUnit.MILLISECONDS))
                        .as("B 未放行时不能再次进入执行器").isFalse();
            } finally {
                runner.release.countDown();
            }
            var completedB = b.get(3, TimeUnit.SECONDS);
            assertThat(retry.get(3, TimeUnit.SECONDS)).isEqualTo(completedB);
            var completedC = c.get(3, TimeUnit.SECONDS);
            assertThat(completedC.requestId()).isEqualTo("c");
            assertThat(calls.get()).isEqualTo(2);
            assertThat(workspace.history()).containsExactly(completedB, completedC);
        }
    }

    @Test
    void runnerExceptionDoesNotBlockLaterSubmissions() throws Exception {
        var workspace = new Workspace(UUID.randomUUID(), (id, scenario) -> {
            if (scenario == BALANCE_LAST) {
                throw new IllegalStateException("runner stopped");
            }
            return new LocalTestRunner().execute(id, scenario);
        });
        assertThatThrownBy(() -> workspace.submit("b", BALANCE_LAST))
                .isInstanceOf(IllegalStateException.class).hasMessage("runner stopped");
        // 换线程提交，避免原线程可重入掩盖锁未释放的问题。
        try (var pool = Executors.newSingleThreadExecutor()) {
            var c = pool.submit(() -> workspace.submit("c", ROUND_EACH));
            assertThat(c.get(3, TimeUnit.SECONDS).requestId()).isEqualTo("c");
        }
    }

    @Test
    void sameInputWithANewRequestIdRunsAgain() {
        var executions = new AtomicInteger();
        var workspace = new Workspace(UUID.randomUUID(), (id, scenario) -> {
            executions.incrementAndGet();
            return new LocalTestRunner().execute(id, scenario);
        });

        var first = workspace.submit("a", ROUND_EACH);
        var retest = workspace.submit("b", ROUND_EACH);

        assertThat(retest.runId()).isNotEqualTo(first.runId());
        assertThat(retest.report()).isEqualTo(first.report());
        assertThat(executions.get()).isEqualTo(2);
        assertThat(workspace.history()).containsExactly(first, retest);
    }

    @Test
    void simultaneousRetriesInvokeRunnerOnlyOnce() throws Exception {
        var executions = new AtomicInteger();
        var workspace = new Workspace(UUID.randomUUID(), (id, scenario) -> {
            executions.incrementAndGet();
            return new LocalTestRunner().execute(id, scenario);
        });

        int clients = 12;
        var start = new CyclicBarrier(clients);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<Workspace.Run>>();
            for (int i = 0; i < clients; i++) {
                results.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return workspace.submit("same-request", ROUND_EACH);
                }));
            }
            var first = results.getFirst().get(5, TimeUnit.SECONDS);
            for (var result : results) {
                assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo(first);
            }
        }
        // 只看 Map 的大小会漏掉“执行了多次，最后一次覆盖前一次”的错误。
        assertThat(executions.get()).isEqualTo(1);
        assertThat(workspace.history()).hasSize(1);
    }
}
