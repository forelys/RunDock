package dev.serink.rundock;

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
