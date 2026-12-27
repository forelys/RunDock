package dev.serink.rundock.workspace;

import dev.serink.rundock.runtime.LocalTestRunner;
import dev.serink.rundock.runtime.TestRunner;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static dev.serink.rundock.runtime.TestRunner.Scenario.ROUND_EACH;
import static dev.serink.rundock.workspace.Workspace.Mode.MULTI;
import static dev.serink.rundock.workspace.Workspace.Mode.ONCE;
import static dev.serink.rundock.workspace.Workspace.State.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;

class WorkspaceLifetimeTest {
    private final AtomicReference<Instant> time = new AtomicReference<>(Instant.EPOCH);
    private final AtomicInteger releases = new AtomicInteger();
    private final TestRunner runner = new LocalTestRunner() {
        public void release(UUID id) { releases.incrementAndGet(); }
    };

    private void at(long seconds) { time.set(Instant.ofEpochSecond(seconds)); }

    @Test
    void replayAndReadsDoNotExtendIdleDeadline() {
        var w = new Workspace(UUID.randomUUID(), runner, MULTI, time::get);
        at(30);
        var first = w.submit("a", ROUND_EACH);
        at(89);
        assertThat(w.history()).containsExactly(first);
        assertThat(w.submit("a", ROUND_EACH)).isEqualTo(first);
        assertThat(w.status().expiresAt()).isEqualTo(Instant.ofEpochSecond(90));
        at(90);
        assertThatThrownBy(w::renew).isInstanceOf(Workspace.Released.class);
        assertThatThrownBy(() -> w.submit("b", ROUND_EACH)).isInstanceOf(Workspace.Released.class);
        assertThat(w.status().state()).isEqualTo(EXPIRED);
        w.reap(w.status());
        w.release();
        assertThat(releases).hasValue(1);
    }

    @Test
    void renewalCannotExceedMaximumLifetime() {
        var w = new Workspace(UUID.randomUUID(), runner, MULTI, time::get);
        for (int t : new int[]{50, 100, 150, 200, 239}) {
            at(t);
            w.renew();
        }
        assertThat(w.status().expiresAt()).isEqualTo(Instant.ofEpochSecond(240));
        at(240);
        assertThatThrownBy(w::renew).isInstanceOf(Workspace.Released.class);
    }

    @Test
    void staleScanCannotDeleteRenewedLease() throws Exception {
        var w = new Workspace(UUID.randomUUID(), runner, MULTI, time::get);
        var scanned = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var scan = pool.submit(() -> {
                var old = w.status();
                scanned.countDown();
                if (!resume.await(3, SECONDS)) throw new AssertionError();
                w.reap(old);
                return true;
            });
            assertThat(scanned.await(3, SECONDS)).isTrue();
            at(59);
            w.renew();
            at(60);
            resume.countDown();
            scan.get(3, SECONDS);
            assertThat(releases).hasValue(0);
            assertThat(w.status().state()).isEqualTo(READY);
        }
    }

    @Test
    void cleanupWinsAndLateRenewalCannotReopen() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var w = new Workspace(UUID.randomUUID(), new LocalTestRunner() {
            public void release(UUID id) {
                entered.countDown();
                try {
                    if (!resume.await(3, SECONDS)) throw new AssertionError();
                } catch (InterruptedException e) { throw new AssertionError(e); }
            }
        }, MULTI, time::get);
        at(60);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var scan = pool.submit(() -> w.reap(w.status()));
            assertThat(entered.await(3, SECONDS)).isTrue();
            assertThat(w.status().state()).isEqualTo(CLEANING);
            var renew = pool.submit(w::renew);
            resume.countDown();
            scan.get(3, SECONDS);
            assertThatThrownBy(() -> renew.get(3, SECONDS)).hasCauseInstanceOf(Workspace.Released.class);
            assertThat(w.status().state()).isEqualTo(RELEASED);
        }
    }

    @Test
    void executionCrossingIdleDeadlineStartsNewIdlePeriodOnExit() {
        var ref = new AtomicReference<Workspace>();
        var w = new Workspace(UUID.randomUUID(), (id, scenario) -> {
            at(80);
            var current = ref.get();
            assertThat(current.status().state()).isEqualTo(RUNNING);
            current.reap(current.status());
            return runner.execute(id, scenario);
        }, MULTI, time::get);
        ref.set(w);
        w.submit("a", ROUND_EACH);
        assertThat(w.status().expiresAt()).isEqualTo(Instant.ofEpochSecond(140));
    }

    @Test
    void cleanupFailureDoesNotLoseCompletedResultOrReexecute() {
        var calls = new AtomicInteger();
        var w = new Workspace(UUID.randomUUID(), new LocalTestRunner() {
            public Report execute(UUID id, Scenario scenario) {
                calls.incrementAndGet();
                return super.execute(id, scenario);
            }
            public void release(UUID id) {
                if (releases.incrementAndGet() == 1) throw new Unavailable("lost response");
            }
        }, ONCE, time::get);
        assertThatThrownBy(w::renew).isInstanceOf(Workspace.SingleUse.class);
        assertThatThrownBy(() -> w.submit("a", ROUND_EACH)).isInstanceOf(TestRunner.Unavailable.class);
        assertThat(w.status().state()).isEqualTo(CLEANING);
        assertThat(w.submit("a", ROUND_EACH)).isEqualTo(w.history().getFirst());
        w.reap(w.status());
        assertThat(w.status().state()).isEqualTo(RELEASED);
        assertThat(calls).hasValue(1);
        assertThat(releases).hasValue(2);
    }

    @Test
    void crossingMaximumLifetimeClosesOnExit() {
        var w = new Workspace(UUID.randomUUID(), (id, scenario) -> {
            at(241);
            return runner.execute(id, scenario);
        }, MULTI, time::get);
        w.submit("a", ROUND_EACH);
        assertThat(w.history()).hasSize(1);
        assertThat(w.status().state()).isEqualTo(RELEASED);
    }

    @Test
    void singleUseCleansUpEvenWhenExecutionIsUnknown() {
        var w = new Workspace(UUID.randomUUID(), new LocalTestRunner() {
            public Report execute(UUID id, Scenario scenario) { throw new Unavailable("lost"); }
            public void release(UUID id) { releases.incrementAndGet(); }
        }, ONCE, time::get);
        assertThatThrownBy(() -> w.submit("a", ROUND_EACH)).isInstanceOf(TestRunner.Unavailable.class);
        assertThat(w.history()).isEmpty();
        assertThat(releases).hasValue(1);
        assertThatThrownBy(() -> w.submit("a", ROUND_EACH)).isInstanceOf(Workspace.Released.class);
    }
}
