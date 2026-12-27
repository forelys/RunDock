package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionDispatcher;
import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.runtime.DockerTestRunner;
import dev.serink.rundock.runtime.SshCommand;
import dev.serink.rundock.runtime.TestRunner;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_INTEGRATION", matches = "true")
@SpringBootTest
@ActiveProfiles("mysql")
class DockerRecoveryTest {
    @Autowired ExecutionStore store;
    @Autowired ExecutionDispatcher dispatcher;
    @Autowired Environment env;
    @Autowired ObjectMapper json;

    // 只在独立子 JVM 中执行，进程退出后父进程只能依赖 MySQL 和 Docker。
    public static void main(String[] args) throws Exception {
        var env = new org.springframework.core.env.StandardEnvironment();
        if (!"true".equals(env.getProperty("RUNDOCK_MYSQL_TEST")) || (args.length != 1 && args.length != 2))
            throw new IllegalStateException("Isolated test only");
        var mapper = new ObjectMapper();
        var db = new ExecutionStore(env, mapper);
        var docker = new DockerTestRunner(new SshCommand(env), mapper);
        var journal = new ResourceJournal(db, docker, InstantSource.system());
        var id = UUID.fromString(args[0]);
        if (args.length == 2) {
            var pool = new WarmPool(db.database(),docker,InstantSource.system(),1,0);
            if (pool.claim(id,Workspace.Mode.MULTI,Exercise.ALLOCATION) == null)
                throw new AssertionError("No stock for crash test");
            Runtime.getRuntime().halt(74);
        }
        var attempt = journal.intent(id, Workspace.Mode.MULTI);
        docker.createOwned(id, attempt);
        Runtime.getRuntime().halt(73);
    }

    @Test
    void deathDuringTransferNeverRestoresOrReissuesClaim() throws Exception {
        var docker = new DockerTestRunner(new SshCommand(env),json);
        var clock = InstantSource.system();
        var original = new ResourceJournal(store,docker,clock,1,0);
        original.refill();
        var slot = new WarmPool(store.database(),docker,clock,1,0).outstanding().getFirst();
        UUID id = UUID.randomUUID();
        var restarted = new ResourceJournal(store,docker,clock,1,0);
        var active = new java.util.concurrent.ConcurrentHashMap<UUID,Workspace>();
        var child = new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-cp",
                System.getProperty("surefire.test.class.path"),DockerRecoveryTest.class.getName(),
                id.toString(),"claim").inheritIO().start();
        try {
            assertThat(child.waitFor(50,TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isEqualTo(74);
            assertThat(restarted.inventory().occupied()).isOne();
            assertThat(restarted.inventory().claiming()).isOne();
            assertThat(restarted.inventory().stock()).isZero();
            assertThat(docker.locate(slot.resource(),slot.attempt())).isEqualTo(slot.cid());
            restarted.reconcile(active);
            restarted.reconcile(active);
            assertThat(active).isEmpty();
            assertThat(docker.exists(slot.resource())).isFalse();
            assertThat(restarted.inventory().occupied()).isZero();
            assertThat(store.history(id)).isEmpty();
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
            docker.removeOwned(slot.resource(),slot.attempt(),slot.cid());
            new ResourceJournal(store,docker,clock).reconcile(active);
        }
    }

    @Test
    void idleWorkspaceRetainsMemoryButYieldsExecutionSlot() throws Exception {
        var ssh = new SshCommand(env);
        var docker = new DockerTestRunner(ssh,json);
        var now = new java.util.concurrent.atomic.AtomicReference<>(Instant.now());
        var journal = new ResourceJournal(store,docker,now::get);
        var service = new WorkspaceService(docker,now::get,Optional.of(dispatcher),Optional.of(journal));
        var multi = service.create(Workspace.Mode.MULTI).workspaceId();
        var once = service.create(Workspace.Mode.ONCE).workspaceId();
        try {
            service.submit(multi,new WorkspaceService.Submission("a", TestRunner.Scenario.ROUND_EACH,null));
            awaitIdle(service);
            var before = service.capacity();
            assertThat(before.executions().busyWorkers()).isZero();
            assertThat(before.environments().ready()).isEqualTo(2);
            String cid = store.database().queryForObject(
                    "SELECT container_id FROM rundock_workspace WHERE workspace_id=?",String.class,multi.toString());
            assertThat(cid).matches("[0-9a-f]{64}");
            var memory = ssh.run("docker stats --no-stream --format '{{.MemUsage}}' " + cid,new byte[0]);
            assertThat(memory.code()).isZero();
            long t = System.nanoTime();
            service.submit(once,new WorkspaceService.Submission("short", TestRunner.Scenario.BALANCE_LAST,null));
            awaitIdle(service);
            long end = System.nanoTime();
            assertThat(service.capacity().environments().occupied()).isEqualTo(1);
            assertThat(docker.exists(once)).isFalse();
            now.updateAndGet(i -> i.plusSeconds(59));
            service.submit(multi,new WorkspaceService.Submission("b", TestRunner.Scenario.BALANCE_LAST,null));
            awaitIdle(service);
            assertThat(store.find(multi,"b").report().previousActual()).isEqualByComparingTo("0.09");
            now.updateAndGet(i -> i.plusSeconds(60));
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    service.submit(multi,new WorkspaceService.Submission("late",TestRunner.Scenario.ROUND_EACH,null)))
                    .isInstanceOf(Workspace.Released.class);
            long expired = System.nanoTime();
            service.sweep();
            long removed = System.nanoTime();
            assertThat(service.capacity().environments().occupied()).isZero();
            assertThat(docker.exists(multi)).isFalse();
            System.out.printf("Mixed idle=%s shortWithCleanupMs=%d sweepMs=%d%n",
                    memory.stdout(), (end-t)/1000000, (removed-expired)/1000000);
        } finally {
            service.release(multi);
            service.release(once);
        }
    }

    private void awaitIdle(WorkspaceService service) {
        org.awaitility.Awaitility.await().atMost(45, java.util.concurrent.TimeUnit.SECONDS)
                .until(() -> service.capacity().executions().admitted() == 0);
    }

    @Test
    void childJvmDiesBeforeIdWriteback() throws Exception {
        var docker = new DockerTestRunner(new SshCommand(env), json);
        UUID id = UUID.randomUUID();
        String javaExe = System.getProperty("java.home") + "/bin/java";
        var child = new ProcessBuilder(javaExe, "-cp", System.getProperty("surefire.test.class.path"),
                DockerRecoveryTest.class.getName(), id.toString()).inheritIO().start();
        try {
            assertThat(child.waitFor(45, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isEqualTo(73);
            var row = store.database().queryForMap("SELECT * FROM rundock_workspace WHERE workspace_id=?",id.toString());
            assertThat(row.get("container_id")).isNull();
            assertThat(row.get("phase")).isEqualTo("CREATING");
            UUID attempt = UUID.fromString(row.get("attempt_id").toString());
            String cid = docker.locate(id, attempt);
            assertThat(cid).hasSize(64);
            var clock = InstantSource.system();
            var controller = new WorkspaceService(docker, clock, Optional.of(dispatcher),
                    Optional.of(new ResourceJournal(store, docker, clock)));
            assertThat(controller.status(id).expiresAt().toEpochMilli()).isEqualTo(row.get("expires_ms"));
            assertThat(store.database().queryForObject("SELECT container_id FROM rundock_workspace WHERE workspace_id=?",
                    String.class, id.toString())).isEqualTo(cid);
            controller.release(id);
            assertThat(docker.locate(id, attempt)).isEmpty();
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
            var rows = store.database().queryForList("SELECT attempt_id FROM rundock_workspace WHERE workspace_id=?",
                    String.class,id.toString());
            for (String key : rows) {
                UUID attempt = UUID.fromString(key);
                String cid = docker.locate(id, attempt);
                if (!cid.isEmpty()) docker.removeOwned(id, attempt, cid);
            }
        }
    }

    @Test
    void freshControllerRebindsExistingContainerAndLeavesForeignControl() throws Exception {
        var ssh = new SshCommand(env);
        var docker = new DockerTestRunner(ssh, json);
        var clock = InstantSource.fixed(Instant.now());
        UUID id = UUID.randomUUID();
        var original = new ResourceJournal(store, docker, clock);
        UUID attempt = original.intent(id, Workspace.Mode.MULTI);
        String cid = docker.createOwned(id, attempt);
        String foreign = null;
        try {
            docker.executeIn(cid, TestRunner.Scenario.ROUND_EACH);
            foreign = ssh.run("docker run -d --rm --pull=never --network none --read-only --cap-drop ALL "
                    + "--user 65534:65534 --label dev.serink.rundock.undefined.workspace=" + id
                    + " --entrypoint /bin/sleep python:3.12-alpine 180", new byte[0]).stdout();
            assertThat(foreign).matches("[a-f0-9]{64}");
            long start = System.nanoTime();
            var journal = new ResourceJournal(store, docker, clock);
            var controller = new WorkspaceService(docker, clock, Optional.of(dispatcher),
                    Optional.of(journal));
            long attached = System.nanoTime();
            controller.retryUnresolved();
            long again = System.nanoTime();
            System.out.printf("Recovery attach=%dms repeat=%dms%n",
                    (attached - start) / 1000000, (again - attached) / 1000000);
            assertThat(controller.status(id).state()).isEqualTo(Workspace.State.READY);
            assertThat(docker.locate(id, attempt)).isEqualTo(cid);
            assertThat(docker.executeIn(cid, TestRunner.Scenario.BALANCE_LAST).previousActual())
                    .isEqualByComparingTo("0.09");
            controller.release(id);
            controller.retryUnresolved();
            assertThat(docker.locate(id, attempt)).isEmpty();
            assertThat(docker.running(foreign)).isTrue();
        } finally {
            if (foreign != null && foreign.matches("[a-f0-9]{64}")) {
                ssh.run("docker rm -f " + foreign, new byte[0]);
            }
            docker.removeOwned(id, attempt, cid);
        }
    }
}
