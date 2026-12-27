package dev.serink.rundock.runtime;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.revision.AllocationSource;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_INTEGRATION", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"mysql", "docker"})
@org.springframework.test.annotation.DirtiesContext
class MysqlDockerTest {
    @Autowired TestRestTemplate http;
    @Autowired DockerTestRunner docker;
    @Autowired ExecutionStore store;
    @Autowired SshCommand ssh;

    @Test
    @EnabledIfEnvironmentVariable(named = "RUNDOCK_PI", matches = "true")
    void piSession() throws Exception {
        String format = System.getenv().getOrDefault("RUNDOCK_FORMAT", "structured");
        var dir = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("target"), "pi-trial-").toAbsolutePath();
        var created = http.postForEntity("/workspaces", null, JsonNode.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        var id = UUID.fromString(created.getBody().path("workspaceId").asText());
        var root = "/workspaces/" + id;
        String expression;
        var builder = new ProcessBuilder("node.exe", java.nio.file.Path.of("pi/run.mjs").toAbsolutePath().toString(),
                dir.toString(), String.valueOf(java.net.URI.create(http.getRootUri()).getPort()), id.toString(), format);
        builder.directory(dir.toFile());
        builder.redirectErrorStream(true).redirectOutput(dir.resolve("process.log").toFile());
        var environment = builder.environment();
        environment.keySet().removeIf(key -> !java.util.Set.of("SYSTEMROOT","PATH","TEMP","TMP","WINDIR","PATHEXT",
                "RUNDOCK_PROVIDER","RUNDOCK_QWEN_ENV","QWEN_MODEL_ID","QWEN_API_KEY")
                .contains(key.toUpperCase(java.util.Locale.ROOT)));
        for (String key : new String[]{"HOME","USERPROFILE","PI_CODING_AGENT_DIR"}) environment.put(key,dir.toString());
        Process child = null;
        try {
            child = builder.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(195);
            while (!child.waitFor(20,TimeUnit.SECONDS)) {
                if (System.nanoTime() >= deadline) throw new AssertionError("Pi deadline exceeded");
                var state = http.getForObject(root, JsonNode.class).path("state").asText();
                if (state.equals("READY")) http.postForEntity(root + "/renew",null,JsonNode.class);
            }
            assertThat(child.exitValue()).as("See test process.log").isZero();
            waitReady(root);
            var source = http.getForObject(root + "/source", JsonNode.class);
            var version = source.path("version").asInt(-1);
            var frozen = http.postForObject(root + "/freeze?version=" + version,null,JsonNode.class);
            expression = frozen.get("expression").asText();
            java.nio.file.Files.writeString(dir.resolve("frozen.json"), frozen.toString());
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly().waitFor();
            http.delete(root);
        }
        assertThat(docker.exists(id)).isFalse();
        boolean accepted = independentCheck(expression);
        java.nio.file.Files.writeString(dir.resolve("judge.json"), mapperResult(accepted, store.history(id).size()));
        assertThat(java.nio.file.Files.exists(dir.resolve("trace.jsonl"))).isTrue();
    }

    private String mapperResult(boolean accepted, int attempts) {
        return "{\"accepted\":" + accepted + ",\"runs\":" + attempts + "}";
    }

    @Test
    void editRetryVersionedEvidenceAndFreshAcceptance() {
        var created = http.postForEntity("/workspaces", null, JsonNode.class);
        var id = UUID.fromString(created.getBody().path("workspaceId").asText());
        var root = "/workspaces/" + id;
        String expression;
        try {
            var original = http.getForObject(root + "/source", JsonNode.class);
            assertThat(original.path("version").asInt(-1)).isZero();
            assertThat(original.path("code").asText()).contains("share, share, share");
            assertThat(runPublic(root, id, 0).report().isPassed()).isFalse();
            var patch = Map.of("baseVersion", 0, "expression", "total - 2 * share", "requestId", "fix");
            var receipt = http.postForEntity(root + "/patch", patch, JsonNode.class);
            assertThat(receipt.getStatusCode().value()).isEqualTo(200);
            assertThat(http.postForObject(root + "/patch", patch, JsonNode.class)).isEqualTo(receipt.getBody());
            assertThat(http.postForEntity(root + "/patch",
                    Map.of("baseVersion",0,"expression","share","requestId","old"), JsonNode.class)
                    .getStatusCode().value()).isEqualTo(409);
            assertThat(runPublic(root, id, 1).report().isPassed()).isTrue();
            var retry = http.postForEntity(root + "/runs",
                    Map.of("scenario","PUBLIC_V1","sourceVersion",0,"requestId","v0"),JsonNode.class);
            assertThat(retry.getBody().at("/report/passed").booleanValue()).isFalse();
            assertThat(retry.getBody().path("sourceVersion").asInt(-1)).isZero();
            assertThat(http.postForEntity(root + "/runs",
                    Map.of("scenario","PUBLIC_V1","sourceVersion",0,"requestId","late"),JsonNode.class)
                    .getStatusCode().value()).isEqualTo(409);
            assertThat(http.postForEntity(root + "/runs",Map.of("scenario","EXIT_7","requestId","fail"),
                    JsonNode.class).getStatusCode().value()).isEqualTo(202);
            waitReady(root);
            assertThat(store.find(id,"fail").report()).isNull();
            var frozen = http.postForObject(root + "/freeze?version=1", null, JsonNode.class);
            expression = frozen.path("expression").asText();
            assertThat(http.postForEntity(root + "/patch",
                    Map.of("baseVersion",1,"expression","share","requestId","late"),JsonNode.class)
                    .getStatusCode().value()).isEqualTo(409);
        } finally {
            http.delete(root);
        }
        assertThat(docker.exists(id)).isFalse();
        assertThat(independentCheck(expression)).isTrue();
        assertThat(independentCheck("total - 2 * share + (total * (9 + 1) - 1)")).isFalse();
    }

    private ExecutionStore.Execution runPublic(String root, UUID id, int version) {
        var request = Map.of("requestId", "v" + version, "scenario", "PUBLIC_V1", "sourceVersion",version);
        var accepted = http.postForEntity(root + "/runs", request, JsonNode.class);
        assertThat(accepted.getStatusCode().value()).isEqualTo(202);
        waitReady(root);
        var result = store.find(id, "v" + version);
        assertThat(result.sourceVersion()).isEqualTo(version);
        assertThat(result.runId().toString()).isEqualTo(accepted.getBody().path("runId").asText());
        return result;
    }

    private void waitReady(String root) {
        await().atMost(40, TimeUnit.SECONDS).until(() ->
                http.getForObject(root, JsonNode.class).path("state").asText().equals("READY"));
    }

    private boolean independentCheck(String expression) {
        UUID id = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        String cid = docker.createOwned(id, attempt);
        try {
            String program = AllocationSource.render(expression) + """

                    from pathlib import Path
                    assert not Path('/work/last-actual').exists()
                    for cents, expected in [(10,[3,3,4]),(12,[4,4,4]),(11,[4,4,3]),(1,[0,0,1])]:
                        if allocate(Decimal(cents)/100) != [Decimal(x)/100 for x in expected]:
                            print("wrong")
                            break
                    else:
                        print("passed")
                    """;
            var result = ssh.run("docker exec -i " + cid + " python -I -B -",
                    program.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertThat(result.code()).isZero();
            return result.stdout().equals("passed");
        } finally {
            docker.removeOwned(id,attempt,cid);
        }
    }

    @Test
    void stopRemovesLiveContainerAndFencesNextSubmission() {
        var created = http.postForEntity("/workspaces", null, JsonNode.class);
        UUID id = UUID.fromString(created.getBody().path("workspaceId").asText());
        String root = "/workspaces/" + id;
        try {
            var accepted = http.postForEntity(root + "/runs",
                    Map.of("requestId", "slow", "scenario", "SLOW"), JsonNode.class);
            assertThat(accepted.getStatusCode().value()).isEqualTo(202);
            await().atMost(15, TimeUnit.SECONDS).pollInterval(1, TimeUnit.SECONDS)
                    .until(() -> {
                        var top = ssh.run("docker top rundock-" + id + " -eo pid,comm", new byte[0]);
                        assertThat(top.code()).isZero();
                        return top.stdout().contains("python");
                    });
            String cancel = root + "/runs/" + accepted.getBody().path("runId").asText() + "/cancel";
            var response = http.postForEntity(cancel, null, JsonNode.class);
            assertThat(response.getStatusCode().value()).isEqualTo(202);
            await().atMost(45, TimeUnit.SECONDS).pollInterval(1, TimeUnit.SECONDS)
                    .until(() -> store.find(id, "slow").state().name().equals("CANCELLED"));
            assertThat(docker.exists(id)).isFalse();
            assertThat(store.find(id, "slow").report()).isNull();
            assertThat(http.postForEntity(root + "/runs", Map.of("requestId","b","scenario","ROUND_EACH"),
                    JsonNode.class).getStatusCode().value()).isEqualTo(410);
        } finally {
            http.delete(root);
        }
    }

    @Test
    void acceptedRunSurvivesContainerRemoval() {
        var created = http.postForEntity("/workspaces?mode=ONCE", null, JsonNode.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        var id = UUID.fromString(created.getBody().path("workspaceId").asText());
        String root = "/workspaces/" + id;
        var request = Map.of("requestId", "one", "scenario", "BALANCE_LAST");
        try {
            var accepted = http.postForEntity(root + "/runs", request, JsonNode.class);
            assertThat(accepted.getStatusCode().value()).isEqualTo(202);
            String runId = accepted.getBody().path("runId").asText();
            await().atMost(60, TimeUnit.SECONDS).until(() ->
                    http.getForObject(root, JsonNode.class).path("state").asText().equals("RELEASED"));
            assertThat(docker.exists(id)).isFalse();
            var history = http.getForObject(root + "/runs", JsonNode.class);
            assertThat(history).hasSize(1);
            assertThat(history.at("/0/runId").asText()).isEqualTo(runId);
            assertThat(history.at("/0/state").asText()).isEqualTo("FINISHED");
            assertThat(store.find(id, "one").report().actual()).isEqualByComparingTo("0.10");
            var replay = http.postForEntity(root + "/runs", request, JsonNode.class);
            assertThat(replay.getStatusCode().value()).isEqualTo(200);
            assertThat(replay.getBody()).isEqualTo(history.get(0));
        } finally {
            http.delete(root);
        }
    }
}
