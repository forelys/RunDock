package dev.serink.rundock.runtime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class BenchmarkTest {
    @Test
    void cleanHandoffIsRequired() throws Exception {
        var mapper = new ObjectMapper();
        var seen = new HashSet<String>();
        checkIdentity(seen, "first");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> checkIdentity(seen, "first"))
                .isInstanceOf(AssertionError.class);
        assertThat(mapper.readTree(Files.readString(Path.of("scripts/bench-plan.json"))).size()).isEqualTo(3);
    }

    private void checkIdentity(Set<String> seen, String container) {
        assertThat(container).isNotBlank();
        assertThat(seen.add(container)).as("container handed off twice").isTrue();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RUNDOCK_BENCH", matches = "true")
    void benchmark() throws Exception {
        var ssh = new SshCommand(new StandardEnvironment());
        var mapper = new ObjectMapper();
        var seen = new HashSet<String>();
        var plan = mapper.readTree(Files.readString(Path.of("scripts/bench-plan.json")));
        var source = Files.readString(Path.of("src/main/resources/allocation.py"));
        var script = Files.readString(Path.of("scripts/benchmark.py"));
        for (var load : plan) {
            for (String mode : new String[]{"fresh", "reuse", "warm"}) {
                var input = "sample = " + mapper.writeValueAsString(source) + "\nplan = " + load
                        + "\nmode = '" + mode + "'\n" + script;
                var response = ssh.run("python3 -", input.getBytes(java.nio.charset.StandardCharsets.UTF_8), 150);
                assertThat(response.code()).as(response.stdout()).isZero();
                var result = mapper.readTree(response.stdout());
                assertThat(result.path("remaining").asInt(-1)).isZero();
                assertThat(result.path("rows").size()).isEqualTo(load.path("count").asInt());
                for (var row : result.path("rows")) {
                    checkIdentity(seen, row.path("cid").asText());
                    if (mode.equals("fresh")) checkIdentity(seen, row.path("secondCid").asText());
                }
                Files.writeString(Path.of("target", "bench-" + load.path("name").asText() + "-" + mode + ".json"),
                        response.stdout());
            }
        }
    }
}
