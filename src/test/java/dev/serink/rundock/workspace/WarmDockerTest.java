package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.runtime.DockerTestRunner;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_INTEGRATION", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "rundock.warm.project=1")
@ActiveProfiles({"mysql","docker"})
@org.springframework.test.annotation.DirtiesContext
class WarmDockerTest {
    @Autowired TestRestTemplate http;
    @Autowired ExecutionStore store;
    @Autowired DockerTestRunner docker;
    @Autowired ResourceJournal journal;

    private UUID waitStock() {
        await().atMost(50,TimeUnit.SECONDS).pollInterval(500,TimeUnit.MILLISECONDS).until(() ->
                http.getForObject("/workspaces/capacity",JsonNode.class).at("/environments/stock").asInt() == 1);
        return UUID.fromString(store.database().queryForObject(
                "SELECT resource_id FROM rundock_warm WHERE phase='STOCK'",String.class));
    }

    @Test
    void claimRunAndRefillOverHttp() {
        try {
            UUID first = waitStock();
            var created = http.postForObject("/workspaces?exercise=" + Exercise.ORDER_PROJECT,null,JsonNode.class);
            var id = UUID.fromString(created.required("workspaceId").asText());
            var root = "/workspaces/" + id;
            UUID replacement;
            try {
                assertThat(created.required("warmHit").asBoolean()).isTrue();
                assertThat(id).isNotEqualTo(first);
                String cid = store.database().queryForObject(
                        "SELECT container_id FROM rundock_workspace WHERE workspace_id=?",String.class,id.toString());
                assertThat(docker.locate(first,null)).isEqualTo(cid);
                var response = http.postForEntity(root+"/runs",Map.of("scenario","PUBLIC_V1",
                        "requestId","public","sourceVersion",0),JsonNode.class);
                assertThat(response.getStatusCode().value()).isEqualTo(202);
                await().atMost(45,TimeUnit.SECONDS).until(() -> !store.find(id,"public").pending());
                var report = store.find(id,"public").report().project();
                assertThat(report.tests()).isEqualTo(2);
                assertThat(report.failed()).isEqualTo(2);
                replacement = waitStock();
                assertThat(replacement).isNotEqualTo(first);
                assertThat(journal.inventory().occupied()).isEqualTo(2);
            } finally {
                http.delete(root);
            }
            assertThat(docker.exists(first)).isFalse();
            assertThat(docker.exists(replacement)).isTrue();
            assertThat(journal.inventory().occupied()).isOne();
            journal.closePool();
            assertThat(docker.exists(replacement)).isFalse();
            assertThat(journal.inventory().occupied()).isZero();
        } finally { journal.closePool(); }
    }
}
