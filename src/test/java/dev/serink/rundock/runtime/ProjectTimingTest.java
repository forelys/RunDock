package dev.serink.rundock.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ProjectTimingTest {
    @Test void timingSurvivesStorageAndLegacyReportsStayReadable() throws Exception {
        var json = new ObjectMapper();
        String old = """
                {"amounts":[],"project":{"tests":2,"failed":0,"summary":"ok"}}
                """;
        var legacy = json.readValue(old,TestRunner.Report.class);
        assertThat(legacy.isPassed()).isTrue();
        assertThat(legacy.project().queueUs()).isNull();
        var timed = legacy.timed(37,123);
        var saved = json.readValue(json.writeValueAsString(timed),TestRunner.Report.class);
        assertThat(saved.project().queueUs()).isEqualTo(37L);
        assertThat(saved.project().execUs()).isEqualTo(123L);
        assertThat(saved.isPassed()).isTrue();
    }
}
