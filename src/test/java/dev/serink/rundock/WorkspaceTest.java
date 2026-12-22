package dev.serink.rundock;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static dev.serink.rundock.TestRunner.Scenario.ROUND_EACH;
import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceTest {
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
