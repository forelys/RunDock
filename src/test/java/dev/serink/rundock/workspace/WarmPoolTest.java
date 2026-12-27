package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.runtime.DockerTestRunner;
import dev.serink.rundock.runtime.TestRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
class WarmPoolTest {
    @Autowired ExecutionStore store;
    private final DockerTestRunner docker = mock(DockerTestRunner.class);
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());
    private final ConcurrentHashMap<UUID,Workspace> active = new ConcurrentHashMap<>();
    private final String cid = "a".repeat(64);

    @Test
    void reservationSurvivesLostCreateAndKeepsQuotaUntilDeletionIsConfirmed() {
        var journal = new ResourceJournal(store,docker,now::get,1,0);
        when(docker.createWarm(any(),any(),eq(false))).thenThrow(new TestRunner.Unavailable("lost response"));
        assertThatThrownBy(journal::refill).isInstanceOf(TestRunner.Unavailable.class);
        assertThat(journal.inventory().warming()).isOne();
        var restart = new ResourceJournal(store,docker,now::get,1,0);
        when(docker.locate(any(),any())).thenThrow(new TestRunner.Unavailable("offline"))
                .thenReturn(cid,"b".repeat(64),cid);
        doThrow(new TestRunner.Unavailable("unconfirmed")).doNothing().when(docker).removeOwned(any(),any(),eq(cid));
        restart.reconcile(active);
        assertThat(restart.inventory().cleaning()).isOne();
        restart.reconcile(active);
        assertThat(restart.inventory().occupied()).isOne();
        restart.reconcile(active);
        verify(docker,never()).removeOwned(any(),any(),eq("b".repeat(64)));
        restart.reconcile(active);
        restart.reconcile(active);
        assertThat(restart.inventory().occupied()).isZero();
        verify(docker,times(2)).removeOwned(any(),any(),eq(cid));
        verify(docker,times(1)).createWarm(any(),any(),anyBoolean());
    }

    @Test
    void identityMismatchDoesNotDeleteOrDeliverAndExpiredStockIsNeverHandedOut() {
        var journal = new ResourceJournal(store,docker,now::get,1,0);
        when(docker.createWarm(any(),any(),eq(false))).thenReturn(cid);
        journal.refill();
        now.updateAndGet(t -> t.plusSeconds(180));
        when(docker.locate(any(),any())).thenReturn("e".repeat(64),cid);
        journal.reconcile(active);
        assertThat(journal.inventory().cleaning()).isOne();
        verify(docker,never()).removeOwned(any(),any(),any());
        when(docker.createOwned(any(),any())).thenReturn("f".repeat(64));
        assertThat(journal.create(active,UUID.randomUUID(),Workspace.Mode.MULTI,Exercise.ALLOCATION)).isFalse();
        journal.reconcile(active);
        verify(docker).removeOwned(any(),any(),eq(cid));
        active.values().forEach(Workspace::release);
        assertThat(journal.inventory().occupied()).isZero();
    }

    @Test
    void failedTransferRollsBackAndDeliveredResourceRestartsOnOriginalLease() {
        var journal = new ResourceJournal(store,docker,now::get,1,0);
        var existing = UUID.randomUUID();
        when(docker.createOwned(any(),any())).thenReturn("c".repeat(64));
        journal.create(active,existing,Workspace.Mode.ONCE);
        active.get(existing).release();
        when(docker.createWarm(any(),any(),eq(false))).thenReturn(cid);
        when(docker.matchesWarm(any(),any(),eq(cid),eq(false))).thenReturn(true);
        journal.refill();
        assertThatThrownBy(() -> journal.create(active,existing,Workspace.Mode.MULTI))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(journal.inventory().stock()).isOne();
        var restart = new ResourceJournal(store,docker,now::get,1,0);
        restart.reconcile(active);
        UUID id = UUID.randomUUID();
        assertThat(restart.create(active,id,Workspace.Mode.MULTI,Exercise.RESCHEDULE)).isTrue();
        var deadline = active.get(id).status().expiresAt().toEpochMilli();
        var slot = store.database().queryForMap("""
                SELECT p.resource_id,p.attempt_id FROM rundock_warm p JOIN rundock_workspace w
                ON p.attempt_id=w.attempt_id WHERE w.workspace_id=?
                """,id.toString());
        var resource = UUID.fromString(slot.get("resource_id").toString());
        var attempt = UUID.fromString(slot.get("attempt_id").toString());
        assertThat(resource).isNotEqualTo(id);
        when(docker.locate(resource,attempt)).thenReturn(cid);
        when(docker.running(cid)).thenReturn(true);
        active.clear();
        now.updateAndGet(t -> t.plusSeconds(25));
        var recovered = new ResourceJournal(store,docker,now::get);
        recovered.reconcile(active);
        recovered.reconcile(active);
        assertThat(active.get(id).status().expiresAt().toEpochMilli()).isEqualTo(deadline);
        active.get(id).release();
        verify(docker).removeOwned(resource,attempt,cid);
        assertThat(recovered.inventory().occupied()).isZero();
    }

    @Test
    void oneStockTwoApplicantsAndNoReturn() throws Exception {
        var journal = new ResourceJournal(store,docker,now::get,0,1);
        when(docker.createWarm(any(),any(),eq(true))).thenReturn(cid);
        when(docker.matchesWarm(any(),any(),eq(cid),eq(true))).thenReturn(true);
        when(docker.createProject(any(),any())).thenReturn("b".repeat(64));
        when(docker.createOwned(any(),any())).thenReturn("c".repeat(64));
        journal.refill();
        assertThat(journal.inventory().stock()).isOne();
        assertThat(journal.create(active,UUID.randomUUID(),Workspace.Mode.ONCE,Exercise.ALLOCATION)).isFalse();
        assertThat(journal.inventory().stock()).isOne();
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> apply = () -> {
                barrier.await(5,TimeUnit.SECONDS);
                return journal.create(active,UUID.randomUUID(),Workspace.Mode.MULTI,Exercise.ORDER_PROJECT);
            };
            var a = workers.submit(apply);
            var b = workers.submit(apply);
            assertThat(java.util.List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true,false);
        }
        assertThat(journal.inventory().occupied()).isEqualTo(3);
        assertThat(journal.inventory().stock()).isZero();
        active.values().forEach(Workspace::release);
        verify(docker,times(1)).removeOwned(any(),any(),eq(cid));
        verify(docker,times(1)).createProject(any(),any());
        assertThat(journal.inventory().occupied()).isZero();
    }

    @Test
    void slowRefillHoldsOneSlotButDoesNotBlockColdRequests() throws Exception {
        var journal = new ResourceJournal(store,docker,now::get,1,0);
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        when(docker.createWarm(any(),any(),eq(false))).thenAnswer(inv -> {
            entered.countDown();
            if (!proceed.await(10,TimeUnit.SECONDS)) throw new AssertionError("blocked");
            return cid;
        });
        when(docker.createProject(any(),any())).thenReturn("d".repeat(64));
        try (var worker = Executors.newSingleThreadExecutor()) {
            var filling = worker.submit(journal::refill);
            try {
                assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(journal.inventory().warming()).isOne();
                for (int i=0;i<3;i++) journal.create(active,UUID.randomUUID(),Workspace.Mode.MULTI,Exercise.ORDER_PROJECT);
                assertThatThrownBy(() -> journal.create(active,UUID.randomUUID(),Workspace.Mode.ONCE))
                        .isInstanceOf(ResourceJournal.Full.class);
                journal.reconcile(active);
                verify(docker,never()).locate(any(),any());
            } finally { proceed.countDown(); }
            filling.get(5,TimeUnit.SECONDS);
        }
        active.values().forEach(Workspace::release);
        when(docker.locate(any(),any())).thenReturn(cid);
        new ResourceJournal(store,docker,now::get).reconcile(active);
        assertThat(journal.inventory().occupied()).isZero();
    }
}
