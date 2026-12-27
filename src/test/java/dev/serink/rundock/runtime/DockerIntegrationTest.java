package dev.serink.rundock.runtime;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@EnabledIfEnvironmentVariable(named = "RUNDOCK_INTEGRATION", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("docker")
class DockerIntegrationTest {
    static class TestClock implements InstantSource {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());
        public Instant instant() { return now.get(); }
        void advance(int seconds) { now.updateAndGet(t -> t.plusSeconds(seconds)); }
    }

    @TestConfiguration
    static class Config {
        @Bean @Primary
        TestClock testClock() { return new TestClock(); }
    }

    @Autowired TestClock clock;
    @Autowired TestRestTemplate http;
    @Autowired DockerTestRunner docker;

    UUID create() {
        return create("");
    }

    UUID create(String query) {
        var response = http.postForEntity("/workspaces" + query, null, JsonNode.class);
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
    void failedSingleUseIsRemovedBeforeReplay() {
        UUID id = create("?mode=ONCE");
        try {
            var failure = run(id, "a", "EXIT_7");
            assertThat(failure.path("exitCode").asInt()).isEqualTo(7);
            assertThat(docker.exists(id)).isFalse();
            assertThat(run(id, "a", "EXIT_7")).isEqualTo(failure);
            assertThat(docker.exists(id)).isFalse();
        } finally {
            http.delete("/workspaces/{id}", id);
        }
    }

    @Test
    void renewedContainerSurvivesOriginalDeadlineThenExpiresAutomatically() {
        UUID id = create();
        try {
            run(id, "a", "ROUND_EACH");
            clock.advance(50);
            var renew = http.postForEntity("/workspaces/{id}/renew", null, JsonNode.class, id);
            assertThat(renew.getStatusCode().value()).isEqualTo(200);
            clock.advance(11);
            var second = run(id, "b", "BALANCE_LAST");
            assertThat(second.at("/report/previousActual").decimalValue()).isEqualByComparingTo("0.09");
            clock.advance(60);
            await().atMost(40, TimeUnit.SECONDS).until(() ->
                    http.getForObject("/workspaces/{id}", JsonNode.class, id).path("state").asText().equals("RELEASED"));
            assertThat(docker.exists(id)).isFalse();
            assertThat(http.postForEntity("/workspaces/{id}/renew", null, JsonNode.class, id)
                    .getStatusCode().value()).isEqualTo(410);
        } finally {
            http.delete("/workspaces/{id}", id);
        }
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
