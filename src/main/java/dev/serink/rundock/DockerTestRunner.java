package dev.serink.rundock;

import java.io.IOException;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
@Profile("docker")
final class DockerTestRunner implements TestRunner {
    private static final String LABEL = "dev.serink.rundock.workspace=";
    private static final byte[] EMPTY = new byte[0];
    private final byte[] script;
    private final SshCommand ssh;
    private final ObjectReader reader;

    DockerTestRunner(SshCommand ssh, ObjectMapper mapper) throws IOException {
        this.ssh = ssh;
        reader = mapper.readerFor(Report.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        script = new ClassPathResource("allocation.py").getContentAsByteArray();
    }

    @Override
    public void open(UUID id) {
        var result = ssh.run("docker run -d --rm --pull=never --network none --read-only "
                + "--user 65534:65534 --cap-drop ALL --security-opt=no-new-privileges "
                + "--cpus 0.5 --memory 128m --pids-limit 32 "
                + "--tmpfs /work:rw,noexec,nosuid,nodev,size=4m,mode=1777 "
                + "--label " + LABEL + id + " --name rundock-" + id
                + " --entrypoint /bin/sleep python:3.12-alpine 300", EMPTY);
        if (result.code() != 0 || !result.stdout().matches("[a-f0-9]{64}")) {
            throw new Unavailable("Docker creation failed");
        }
    }

    @Override
    public Report execute(UUID id, Scenario scenario) {
        var result = ssh.run("docker exec -i rundock-" + id + " python -I -B - " + scenario.name(), script);
        if (result.code() == 7 && scenario == Scenario.EXIT_7) throw new SampleExited();
        if (result.code() != 0 || scenario == Scenario.EXIT_7) throw new Unavailable("Docker execution failed");
        try {
            Report report = reader.readValue(result.stdout());
            if (report != null && report.expected() != null && report.actual() != null
                    && report.amounts().size() == 3) return report;
        } catch (JsonProcessingException invalid) {
            throw new Unavailable("Invalid sample JSON");
        }
        throw new Unavailable("Incomplete sample report");
    }

    private String container(UUID id) {
        var result = ssh.run("docker ps -aq --no-trunc --filter label=" + LABEL + id, EMPTY);
        if (result.code() != 0 || !result.stdout().matches("(?:[a-f0-9]{64})?")) {
            throw new Unavailable("Cannot identify workspace container");
        }
        return result.stdout();
    }

    boolean exists(UUID id) {
        return !container(id).isEmpty();
    }

    @Override
    public void requestStop(UUID id) {
        String target = container(id);
        if (!target.isEmpty()) ssh.run("docker kill " + target, EMPTY);
    }

    @Override
    public void release(UUID id) {
        String target = container(id);
        if (target.isEmpty()) return;
        ssh.run("docker rm -f " + target, EMPTY);
        if (exists(id)) throw new Unavailable("Container still exists");
    }
}
