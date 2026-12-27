package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionDispatcher;
import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.runtime.LocalTestRunner;
import dev.serink.rundock.runtime.TestRunner;

import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.sql.DriverManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DuplicateKeyException;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static dev.serink.rundock.runtime.TestRunner.Scenario.ROUND_EACH;
import static java.util.concurrent.TimeUnit.SECONDS;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
class MysqlExecutionTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired ExecutionStore store;
    @Autowired ExecutionDispatcher dispatcher;
    @Autowired Gate runner;

    @TestConfiguration
    static class Config {
        @Bean @Primary
        Gate gate() { return new Gate(); }
    }

    static class Gate extends LocalTestRunner {
        final ConcurrentMap<UUID, CountDownLatch> gates = new ConcurrentHashMap<>();
        @Override public Report execute(UUID id, Scenario scenario) {
            var gate = gates.get(id);
            try {
                if (gate != null && !gate.await(20, SECONDS)) throw new Unavailable("gate timeout");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Unavailable("interrupted");
            }
            return super.execute(id, scenario);
        }
    }

    UUID create() throws Exception {
        var result = mvc.perform(post("/workspaces")).andExpect(status().isCreated()).andReturn();
        return UUID.fromString(mapper.readTree(result.getResponse().getContentAsString()).get("workspaceId").asText());
    }

    ResultActions submit(UUID id, String key, String sample) throws Exception {
        return mvc.perform(post("/workspaces/{id}/runs", id).contentType(APPLICATION_JSON)
                .content("""
                        {"requestId":"%s","scenario":"%s"}
                        """.formatted(key, sample)));
    }

    @Test
    void failedRemovalKeepsStopPendingUntilReaperConfirms() {
        UUID id = UUID.randomUUID();
        var removals = new AtomicInteger();
        var w = new Workspace(id, new LocalTestRunner() {
            @Override public void release(UUID workspace) {
                if (removals.incrementAndGet() == 1) throw new Unavailable("not confirmed");
            }
        });
        var entry = w.enqueue(store, "stop", ROUND_EACH);
        assertThat(store.claim(entry.runId())).isTrue();
        dispatcher.cancel(w, id, entry.runId(), false);
        assertThatThrownBy(() -> w.runClaimed(store, entry)).isInstanceOf(TestRunner.Unavailable.class);
        assertThat(store.find(id, "stop").state()).isEqualTo(ExecutionStore.State.STOPPING);
        assertThat(w.status().state()).isEqualTo(Workspace.State.CLEANING);
        w.reap(w.status());
        w.reap(w.status());
        assertThat(store.find(id, "stop").state()).isEqualTo(ExecutionStore.State.CANCELLED);
        assertThat(removals).hasValue(2);
    }

    @Test
    void realTimerUsesRemainingLifetimeAndSuppressesLateResult() throws Exception {
        UUID id = UUID.randomUUID();
        var now = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.EPOCH);
        var signal = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var w = new Workspace(id, new LocalTestRunner() {
            @Override public void requestStop(UUID workspace) { signal.countDown(); }
            @Override public Report execute(UUID workspace, Scenario scenario) {
                entered.countDown();
                try { assertThat(signal.await(8, SECONDS)).isTrue(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return super.execute(workspace, scenario);
            }
        }, Workspace.Mode.MULTI, now::get);
        var entry = w.enqueue(store, "timeout", ROUND_EACH);
        now.set(java.time.Instant.EPOCH.plusSeconds(238));
        assertThat(dispatcher.dispatch(w, entry)).isTrue();
        assertThat(entered.getCount()).isZero();
        assertThat(store.find(id,"timeout").state()).isEqualTo(ExecutionStore.State.TIMED_OUT);
        assertThat(store.find(id,"timeout").report()).isNull();
    }

    @Test
    void timeoutWinsBeforeInvocationAndLateCancelDoesNotChangeReason() {
        var id = UUID.randomUUID();
        var w = new Workspace(id, (wid, scenario) -> { throw new AssertionError("unexpected launch"); });
        var entry = w.enqueue(store, "timeout", ROUND_EACH);
        assertThat(store.claim(entry.runId())).isTrue();
        assertThat(dispatcher.cancel(w,id,entry.runId(),true).state().name()).isEqualTo("TIMING_OUT");
        assertThat(dispatcher.cancel(w,id,entry.runId(),false).state().name()).isEqualTo("TIMING_OUT");
        w.runClaimed(store,entry);
        assertThat(store.find(id,"timeout").state().name()).isEqualTo("TIMED_OUT");
    }

    @Test
    void queuedCancellationPreventsClaim() {
        var id = UUID.randomUUID();
        var w = new Workspace(id, (wid, scenario) -> { throw new AssertionError("unexpected launch"); });
        var entry = w.enqueue(store, "queued", ROUND_EACH);
        assertThat(dispatcher.cancel(w,id,entry.runId(),false).state().name()).isEqualTo("CANCELLED");
        assertThat(dispatcher.dispatch(w,entry)).isFalse();
        assertThat(w.status().state()).isEqualTo(Workspace.State.RELEASED);
    }

    @Test
    void cancellationReturnsBeforeExitAndDiscardsLateSuccess() throws Exception {
        UUID id = create();
        var gate = new CountDownLatch(1);
        runner.gates.put(id, gate);
        try {
            submit(id, "a", "BALANCE_LAST");
            await().until(() -> store.find(id,"a").state() == ExecutionStore.State.RUNNING);
            var run = store.find(id,"a").runId();
            for (int i = 0; i < 2; i++) {
                mvc.perform(post("/workspaces/{id}/runs/{run}/cancel", id, run))
                        .andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("STOPPING"));
            }
            submit(id, "b", "ROUND_EACH").andExpect(status().isConflict());
        } finally { gate.countDown(); }
        await().until(() -> !store.find(id,"a").pending());
        assertThat(store.find(id,"a").state().name()).isEqualTo("CANCELLED");
        assertThat(store.find(id,"a").report()).isNull();
        submit(id, "c", "ROUND_EACH").andExpect(status().isGone());
    }

    @Test
    void firstResponseContainsDurableQueuedId() throws Exception {
        UUID id = create();
        submit(id, "a", "ROUND_EACH").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("QUEUED")).andExpect(jsonPath("$.runId").isNotEmpty());
        await().until(() -> !store.find(id, "a").pending());
        assertThat(store.find(id, "a").report().isPassed()).isFalse();
        assertThatThrownBy(() -> store.insert(id, "a", ROUND_EACH)).isInstanceOf(DuplicateKeyException.class);
        submit(id, "A", "EXIT_7").andExpect(status().isAccepted());
        await().until(() -> !store.find(id, "A").pending());
        assertThat(store.find(id, "A").exitCode()).isEqualTo(7);
        assertThat(store.history(id)).hasSize(2);
    }

    @Test
    void twoWorkersRaceOnlyWinnerStartsAndLateWriteCannotReplaceResult() throws Exception {
        UUID id = UUID.randomUUID();
        var calls = new AtomicInteger();
        var w = new Workspace(id, (wid, scenario) -> {
            calls.incrementAndGet();
            return new LocalTestRunner().execute(wid, scenario);
        });
        var entry = w.enqueue(store, "race", ROUND_EACH);
        var start = new CyclicBarrier(2);
        Callable<Boolean> attempt = () -> {
            start.await(5, SECONDS);
            return dispatcher.dispatch(w, entry);
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(attempt);
            var right = pool.submit(attempt);
            assertThat(java.util.List.of(left.get(10, SECONDS), right.get(10, SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(calls).hasValue(1);
        assertThat(dispatcher.cancel(w,id,entry.runId(),false).state()).isEqualTo(ExecutionStore.State.FINISHED);
        assertThat(store.complete(entry.runId(), ExecutionStore.State.UNKNOWN, null, null)).isFalse();
        assertThat(store.find(id, "race").exitCode()).isZero();
    }

    @Test
    void uncertainExitClosesWorkspaceAndPreventsReplayFromStartingAgain() {
        var id = UUID.randomUUID();
        var w = new Workspace(id, (wid, scenario) -> { throw new TestRunner.Unavailable("lost"); });
        var entry = w.enqueue(store, "lost", ROUND_EACH);
        assertThatThrownBy(() -> dispatcher.dispatch(w, entry)).isInstanceOf(TestRunner.Unavailable.class);
        assertThat(w.status().state()).isEqualTo(Workspace.State.RELEASED);
        assertThat(dispatcher.submit(id, w, "lost", ROUND_EACH).state()).isEqualTo(ExecutionStore.State.UNKNOWN);
        assertThat(dispatcher.dispatch(w, entry)).isFalse();
        assertThatThrownBy(() -> dispatcher.submit(id, w, "new", ROUND_EACH)).isInstanceOf(Workspace.Released.class);
    }

    @Test
    void overdueQueuedRunIsNeverStarted() {
        var now = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.EPOCH);
        var id = UUID.randomUUID();
        var w = new Workspace(id, (wid, scenario) -> { throw new AssertionError("late start"); },
                Workspace.Mode.MULTI, now::get);
        var entry = w.enqueue(store, "expired", ROUND_EACH);
        now.set(java.time.Instant.EPOCH.plusSeconds(241));
        assertThat(dispatcher.dispatch(w, entry)).isTrue();
        assertThat(store.find(id, "expired").state()).isEqualTo(ExecutionStore.State.EXPIRED);
        assertThat(w.status().state()).isEqualTo(Workspace.State.RELEASED);
    }

    @Test
    void runningReplayAndIndependentRowLockWhileRunnerWaits() throws Exception {
        UUID id = create();
        var gate = new CountDownLatch(1);
        runner.gates.put(id, gate);
        try {
            submit(id, "a", "BALANCE_LAST").andExpect(status().isAccepted());
            await().until(() -> store.find(id, "a").state() == ExecutionStore.State.RUNNING);
            var runId = store.find(id, "a").runId();
            submit(id, "a", "BALANCE_LAST").andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.runId").value(runId.toString()));
            submit(id, "a", "ROUND_EACH").andExpect(status().isConflict());
            submit(id, "b", "BALANCE_LAST").andExpect(status().isConflict());
            mvc.perform(get("/workspaces/{id}/runs", id)).andExpect(jsonPath("$[0].state").value("RUNNING"));
            try (var c = DriverManager.getConnection(System.getenv("RUNDOCK_DB_URL"),
                    System.getenv("RUNDOCK_DB_USER"), System.getenv("RUNDOCK_DB_PASSWORD"))) {
                c.setAutoCommit(false);
                try (var stmt = c.prepareStatement("SELECT state FROM rundock_execution WHERE run_id=? FOR UPDATE NOWAIT")) {
                    stmt.setString(1, runId.toString());
                    var rs = stmt.executeQuery();
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("RUNNING");
                }
                c.rollback();
            }
        } finally { gate.countDown(); }
        await().until(() -> !store.find(id, "a").pending());
        submit(id, "a", "BALANCE_LAST").andExpect(status().isOk())
                .andExpect(jsonPath("$.report.passed").value(true));
        assertThat(store.history(id)).hasSize(1);
    }

    @Test
    void overflowLeavesNoRecordAndRetryDoesNotConsumeCapacity() throws Exception {
        var gate = new CountDownLatch(1);
        var ids = new java.util.ArrayList<UUID>();
        try {
            for (int i = 0; i < 6; i++) {
                UUID id = create();
                runner.gates.put(id, gate);
                submit(id, "a", "ROUND_EACH").andExpect(status().isAccepted());
                ids.add(id);
            }
            var queued = ids.getLast();
            submit(queued, "a", "ROUND_EACH").andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.state").value("QUEUED"));
            mvc.perform(delete("/workspaces/{id}", queued)).andExpect(status().isConflict());
            UUID excess = create();
            submit(excess, "a", "ROUND_EACH").andExpect(status().isTooManyRequests());
            assertThat(store.history(excess)).isEmpty();
        } finally { gate.countDown(); }
        await().until(() -> ids.stream().noneMatch(id -> store.find(id, "a").pending()));
    }
}
