package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.runtime.DockerTestRunner;
import dev.serink.rundock.runtime.TestRunner;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
class RecoveryTest {
    @Autowired ExecutionStore store;

    @Test
    void environmentBudgetIncludesLostCreationAndUnconfirmedCleanup() {
        var docker = mock(DockerTestRunner.class);
        var journal = new ResourceJournal(store, docker, Instant::now);
        var active = new ConcurrentHashMap<UUID, Workspace>();
        var first = UUID.randomUUID();
        var other = UUID.randomUUID();
        var waiting = UUID.randomUUID();
        var unknown = UUID.randomUUID();
        when(docker.createOwned(any(),any())).thenReturn("a".repeat(64));
        when(docker.locate(eq(unknown),any())).thenReturn("");
        journal.intent(unknown, Workspace.Mode.ONCE);
        for (var id : java.util.List.of(first,other,waiting)) journal.create(active,id,Workspace.Mode.MULTI);
        doThrow(new TestRunner.Unavailable("busy")).doNothing()
                .when(docker).removeOwned(eq(first),any(),any());
        assertThatThrownBy(active.get(first)::release).isInstanceOf(TestRunner.Unavailable.class);
        assertThatThrownBy(() -> journal.create(active,UUID.randomUUID(),Workspace.Mode.ONCE))
                .hasMessage("Environment capacity exhausted");
        verify(docker,times(3)).createOwned(any(),any());
        active.get(first).release();
        active.get(first).release();
        journal.create(active,UUID.randomUUID(),Workspace.Mode.ONCE);
        assertThatThrownBy(() -> journal.create(active,UUID.randomUUID(),Workspace.Mode.ONCE))
                .hasMessage("Environment capacity exhausted");
        active.values().forEach(Workspace::release);
        journal.reconcile(active);
    }

    @Test
    void absentBeforeCreationAndUnreportedExitNeverRestart() {
        var docker = mock(DockerTestRunner.class);
        var journal = new ResourceJournal(store, docker, Instant::now);
        var recovered = new ConcurrentHashMap<UUID, Workspace>();
        var absent = UUID.randomUUID();
        var attempt = journal.intent(absent, Workspace.Mode.MULTI);
        when(docker.locate(absent, attempt)).thenReturn("");
        var interrupted = UUID.randomUUID();
        var interruptedAttempt = journal.intent(interrupted, Workspace.Mode.MULTI);
        String cid = "b".repeat(64);
        when(docker.locate(interrupted, interruptedAttempt)).thenReturn(cid);
        var entry = store.insert(interrupted, "uncertain", TestRunner.Scenario.ROUND_EACH);
        assertThat(store.claim(entry.runId())).isTrue();
        doThrow(new TestRunner.Unavailable("lost response")).doNothing()
                .when(docker).removeOwned(interrupted, interruptedAttempt, cid);
        journal.reconcile(recovered);
        assertThat(store.history(interrupted).getFirst().state()).isEqualTo(ExecutionStore.State.RUNNING);
        journal.reconcile(recovered);
        journal.reconcile(recovered);
        assertThat(store.history(interrupted).getFirst().state()).isEqualTo(ExecutionStore.State.UNKNOWN);
        assertThat(recovered).isEmpty();
        verify(docker,times(2)).removeOwned(interrupted,interruptedAttempt,cid);
        verify(docker,never()).createOwned(any(),any());
        verify(docker,times(1)).locate(absent,attempt);
    }

    @Test
    void savedReportSurvivesIncompleteCleanupAndMismatchedIdentityIsNeverRemoved() {
        var docker = mock(DockerTestRunner.class);
        var journal = new ResourceJournal(store, docker, Instant::now);
        var recovered = new ConcurrentHashMap<UUID, Workspace>();
        UUID id = UUID.randomUUID();
        String cid = "d".repeat(64);
        UUID attempt = journal.intent(id, Workspace.Mode.ONCE);
        when(docker.locate(id, attempt)).thenReturn(cid, "e".repeat(64), cid);
        when(docker.running(cid)).thenReturn(true);
        journal.reconcile(recovered);
        recovered.clear();
        var entry = store.insert(id, "saved", TestRunner.Scenario.EXIT_7);
        store.claim(entry.runId());
        store.complete(entry.runId(), ExecutionStore.State.FINISHED, 7, null);
        journal.reconcile(recovered);
        verify(docker,never()).removeOwned(any(),any(),any());
        journal.reconcile(recovered);
        assertThat(recovered).isEmpty();
        verify(docker).removeOwned(id, attempt, cid);
        assertThat(store.history(id).getFirst().exitCode()).isEqualTo(7);
    }

    @Test
    void restartPreservesLeaseAndDoesNotGuessAfterLookupFailure() {
        var now = new AtomicReference<>(Instant.EPOCH);
        var docker = mock(DockerTestRunner.class);
        var journal = new ResourceJournal(store, docker, now::get);
        UUID id = UUID.randomUUID();
        var attempt = journal.intent(id, Workspace.Mode.MULTI);
        String cid = "a".repeat(64);
        when(docker.running(cid)).thenReturn(true);
        when(docker.locate(id, attempt)).thenThrow(new TestRunner.Unavailable("offline"))
                .thenThrow(new TestRunner.Unavailable("ambiguous")).thenReturn(cid);
        var recovered = new ConcurrentHashMap<UUID, Workspace>();
        journal.reconcile(recovered);
        journal.reconcile(recovered);
        assertThat(recovered).isEmpty();
        verify(docker, never()).removeOwned(any(), any(), any());
        now.set(Instant.ofEpochSecond(45));
        journal.reconcile(recovered);
        assertThat(recovered.get(id).status().expiresAt()).isEqualTo(Instant.ofEpochSecond(60));
        var first = recovered.get(id);
        journal.reconcile(recovered);
        assertThat(recovered.get(id)).isSameAs(first);
        now.set(Instant.ofEpochSecond(61));
        recovered.clear();
        journal.reconcile(recovered);
        journal.reconcile(recovered);
        verify(docker, times(1)).removeOwned(id, attempt, cid);
        assertThat(recovered).isEmpty();
    }
}
