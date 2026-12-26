package dev.serink.rundock;

import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUNDOCK_INTEGRATION", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("docker")
class DockerIntegrationTest {
    @Autowired TestRestTemplate http;
    @Autowired DockerTestRunner docker;

    UUID create() {
        var response = http.postForEntity("/workspaces", null, JsonNode.class);
        assertThat(response.getStatusCode().value()).as(response.toString()).isEqualTo(201);
        return UUID.fromString(response.getBody().path("workspaceId").asText());
    }

    JsonNode run(UUID id, String key, String scenario) {
        var response = http.postForEntity("/workspaces/{id}/runs",
                Map.of("requestId", key, "scenario", scenario), JsonNode.class, id);
        assertThat(response.getStatusCode().value()).as(response.toString()).isEqualTo(200);
        return response.getBody();
    }

    @Test
    void realContainerRetainsFileAcrossProcessExitButNotAcrossWorkspaces() {
        UUID id = create();
        try {
            assertThat(docker.exists(id)).isTrue();
            var first = run(id, "a", "ROUND_EACH");
            assertThat(first.at("/report/actual").decimalValue()).isEqualByComparingTo("0.09");
            var second = run(id, "b", "BALANCE_LAST");
            assertThat(second.at("/report/previousActual").decimalValue()).isEqualByComparingTo("0.09");
            assertThat(second.at("/report/passed").asBoolean()).isTrue();
            var failed = run(id, "c", "EXIT_7");
            assertThat(failed.path("exitCode").asInt()).isEqualTo(7);
            assertThat(failed.path("report").isNull()).isTrue();
            assertThat(run(id, "c", "EXIT_7")).isEqualTo(failed);
            var last = run(id, "d", "ROUND_EACH");
            assertThat(last.at("/report/previousActual").decimalValue()).isEqualByComparingTo("0.10");
            var history = http.getForObject("/workspaces/{id}/runs", JsonNode.class, id);
            assertThat(history).containsExactly(first, second, failed, last);
        } finally {
            http.delete("/workspaces/{id}", id);
        }
        assertThat(docker.exists(id)).isFalse();
        UUID fresh = create();
        try {
            assertThat(run(fresh, "a", "ROUND_EACH").at("/report/previousActual").isNull()).isTrue();
        } finally {
            http.delete("/workspaces/{id}", fresh);
        }
        assertThat(docker.exists(fresh)).isFalse();
    }
}
