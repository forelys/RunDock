package dev.serink.rundock.runtime;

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
public final class DockerTestRunner implements TestRunner {
    private static final String LABEL = "dev.serink.rundock.undefined.workspace=";
    private static final byte[] EMPTY = new byte[0];
    private final byte[] script;
    private final DockerCommand commands;
    private final ObjectReader reader;

    public DockerTestRunner(DockerCommand commands, ObjectMapper mapper) throws IOException {
        this.commands = commands;
        reader = mapper.readerFor(Report.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        script = new ClassPathResource("allocation.py").getContentAsByteArray();
    }

    @Override
    public void open(UUID id) {
        createOwned(id, UUID.randomUUID());
    }

    private static final String PROJECT = "rundock-project:1";
    private static final String PYTHON = "python:3.12-alpine";

    public String createWarm(UUID resource, UUID attempt, boolean project) {
        return createOwned(resource,attempt,project ? PROJECT : PYTHON,480);
    }

    public boolean matchesWarm(UUID resource, UUID attempt, String cid, boolean project) {
        var result = commands.run("docker ps -a --no-trunc --format '{{.ID}} {{.State}} {{.Image}}'"
                + filters(resource,attempt), EMPTY);
        if (result.code() != 0) throw new Unavailable("Cannot inspect warm container");
        return result.stdout().equals(cid + " running " + (project ? PROJECT : PYTHON));
    }

    public String createProject(UUID id, UUID attempt) {
        return createOwned(id,attempt,PROJECT,300);
    }

    public String createOwned(UUID id, UUID attempt) {
        return createOwned(id,attempt,PYTHON,300);
    }

    private String createOwned(UUID id, UUID attempt, String image, int lifetime) {
        var result = commands.run("docker run -d --rm --pull=never --network none --read-only "
                + "--user 65534:65534 --cap-drop ALL --security-opt=no-new-privileges "
                + "--cpus 0.5 --memory 128m --pids-limit 32 "
                + "--tmpfs /work:rw,noexec,nosuid,nodev,size=4m,mode=1777 "
                + "--label dev.serink.rundock.undefined.project=rundock --label dev.serink.rundock.undefined.attempt=" + attempt
                + " --label " + LABEL + id + " --name rundock-" + id
                + " --entrypoint /bin/sleep " + image + " " + lifetime, EMPTY);
        if (result.code() != 0 || !result.stdout().matches("[a-f0-9]{64}")) {
            throw new Unavailable("Docker creation failed");
        }
        return result.stdout();
    }

    @Override
    public Report execute(UUID id, Scenario scenario) {
        return executeIn("rundock-" + id, scenario);
    }

    public Report executeIn(String target, Scenario scenario) {
        if (scenario == Scenario.PUBLIC_V1) throw new Unavailable("Source version required");
        return runPython(target, scenario, script);
    }

    public Report publicTest(String cid, String code) {
        return runPython(cid, Scenario.PUBLIC_V1,
                code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private Report runPython(String target, Scenario scenario, byte[] program) {
        if (!target.matches("[a-f0-9]{64}|rundock-[a-f0-9-]{36}")) throw new Unavailable("Invalid container id");
        var result = commands.run("docker exec -i " + target + " python -I -B - " + scenario.name(), program);
        if (result.code() == 7 && scenario == Scenario.EXIT_7) throw new SampleExited();
        if (result.code() != 0 || scenario == Scenario.EXIT_7) throw new Unavailable("Docker execution failed");
        try {
            Report report = reader.readValue(result.stdout());
            if (report != null && report.project() != null) {
                var resultInfo = report.project();
                if (scenario == Scenario.PUBLIC_V1 && report.amounts().isEmpty() && report.event() == null
                        && resultInfo.tests() >= 0 && resultInfo.failed() >= 0 && resultInfo.summary() != null)
                    return report;
                throw new Unavailable("Invalid project report");
            }
            if (scenario == Scenario.PUBLIC_V1 && report != null && report.event() != null
                    && report.amounts().isEmpty()) return report;
            if (report != null && report.event() == null && report.expected() != null && report.actual() != null
                    && report.amounts().size() == 3) return report;
        } catch (JsonProcessingException invalid) {
            throw new Unavailable("Invalid sample JSON");
        }
        throw new Unavailable("Incomplete sample report");
    }

    private String container(UUID id) {
        return locate(id, null);
    }

    private String filters(UUID id, UUID attempt) {
        return " --filter label=dev.serink.rundock.undefined.project=rundock --filter label=" + LABEL + id
                + (attempt == null ? "" : " --filter label=dev.serink.rundock.undefined.attempt=" + attempt);
    }

    public String locate(UUID id, UUID attempt) {
        var result = commands.run("docker ps -aq --no-trunc" + filters(id,attempt), EMPTY);
        if (result.code() != 0 || !result.stdout().matches("(?:[a-f0-9]{64})?")) {
            throw new Unavailable("Cannot identify workspace container");
        }
        return result.stdout();
    }

    public boolean exists(UUID id) {
        return !container(id).isEmpty();
    }

    public boolean running(String cid) {
        if (!cid.matches("[a-f0-9]{64}")) throw new Unavailable("Invalid container id");
        var result = commands.run("docker inspect --format '{{.State.Running}}' " + cid, EMPTY);
        if (result.code() != 0) throw new Unavailable("Inspect failed");
        return result.stdout().equals("true");
    }

    public void removeOwned(UUID id, UUID attempt, String cid) {
        String target = locate(id, attempt);
        if (target.isEmpty()) return;
        if (!target.equals(cid)) throw new Unavailable("Container identity changed");
        commands.run("docker rm -f " + target, EMPTY);
        if (!locate(id, attempt).isEmpty()) throw new Unavailable("Removal not confirmed");
    }

    public void stopOwned(String cid) {
        if (!cid.matches("[a-f0-9]{64}")) throw new Unavailable("Invalid container id");
        commands.run("docker kill " + cid, EMPTY);
    }

    @Override
    public void requestStop(UUID id) {
        String target = container(id);
        if (!target.isEmpty()) commands.run("docker kill " + target, EMPTY);
    }

    @Override
    public void release(UUID id) {
        String target = container(id);
        if (target.isEmpty()) return;
        commands.run("docker rm -f " + target, EMPTY);
        if (exists(id)) throw new Unavailable("Container still exists");
    }
}
