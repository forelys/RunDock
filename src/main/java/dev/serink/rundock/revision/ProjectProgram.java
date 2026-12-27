package dev.serink.rundock.revision;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

public final class ProjectProgram {
    private ProjectProgram() {}

    public static String render(Map<String,String> files) {
        if (!files.keySet().equals(OrderProject.initial().keySet())) throw new IllegalArgumentException();
        try {
            var runner = new ClassPathResource("project-runner.py").getContentAsString(StandardCharsets.UTF_8);
            byte[] data = new ObjectMapper().writeValueAsBytes(files);
            return "snapshot = '" + Base64.getEncoder().encodeToString(data) + "'\n" + runner;
        } catch (IOException e) {
            throw new IllegalStateException("Project runner unavailable",e);
        }
    }
}
