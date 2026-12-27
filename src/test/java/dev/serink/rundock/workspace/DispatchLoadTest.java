package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionDispatcher;
import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.runtime.LocalTestRunner;
import dev.serink.rundock.runtime.TestRunner;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
class DispatchLoadTest {
    @Autowired ExecutionDispatcher dispatcher;
    @Autowired ExecutionStore store;

    @Test
    void boundedPeakAndCompleteDrain() throws Exception {
        for (int clients : new int[]{1,2,4}) measure(clients);
    }

    private void measure(int clients) throws Exception {
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        var waits = new ConcurrentLinkedQueue<Long>();
        var jobs = new ArrayList<Future<?>>();
        var ready = new CountDownLatch(clients);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(clients)) {
            for (int i = 0; i < 8; i++) {
                var mode = i % 2 == 0 ? Workspace.Mode.ONCE : Workspace.Mode.MULTI;
                jobs.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(5,TimeUnit.SECONDS)) throw new AssertionError("start timeout");
                    var id = UUID.randomUUID();
                    var done = new CountDownLatch(1);
                    long submitted = System.nanoTime();
                    var w = new Workspace(id, (wid,scenario) -> {
                        waits.add((System.nanoTime()-submitted)/1000000);
                        peak.accumulateAndGet(active.incrementAndGet(),Math::max);
                        try {
                            Thread.sleep(400);
                            return new LocalTestRunner().execute(wid,scenario);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(e);
                        } finally {
                            active.decrementAndGet();
                            done.countDown();
                        }
                    },mode,java.time.InstantSource.system());
                    dispatcher.submit(id,w,"load", TestRunner.Scenario.BALANCE_LAST);
                    assertThat(done.await(10,TimeUnit.SECONDS)).isTrue();
                    w.release();
                    assertThat(store.history(id)).singleElement().satisfies(r -> assertThat(r.report().isPassed()).isTrue());
                    return null;
                }));
            }
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();
            long begin = System.nanoTime();
            start.countDown();
            for (var job : jobs) job.get(20,TimeUnit.SECONDS);
            await().pollDelay(java.time.Duration.ZERO).until(() -> dispatcher.usage().admitted() == 0);
            double seconds = (System.nanoTime()-begin)/1e9;
            var ordered = waits.stream().sorted().toList();
            assertThat(ordered).hasSize(8);
            assertThat(peak.get()).isBetween(1,Math.min(2,clients));
            assertThat(dispatcher.usage().busyWorkers()).isZero();
            System.out.printf(java.util.Locale.ROOT,
                    "Load clients=%d peak=%d waitsMs=%s p50=%d p95=%d seconds=%.3f rate=%.2f%n",
                    clients,peak.get(),ordered,ordered.get(3),ordered.get(7),seconds,8/seconds);
        }
    }
}
