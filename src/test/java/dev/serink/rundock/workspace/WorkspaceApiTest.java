package dev.serink.rundock.workspace;

import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class WorkspaceApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private String create() throws Exception {
        return body(mvc.perform(post("/workspaces")).andExpect(status().isCreated()))
                .get("workspaceId").asText();
    }

    private ResultActions submit(String id, String key, String scenario) throws Exception {
        String request = """
                {"requestId":"%s","scenario":"%s"}
                """.formatted(key, scenario);
        return mvc.perform(post("/workspaces/{id}/runs", id)
                .contentType(APPLICATION_JSON).content(request));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    @Test
    void singleUseReplaysFailureButRefusesNewRuns() throws Exception {
        String id = body(mvc.perform(post("/workspaces?mode=ONCE")).andExpect(status().isCreated()))
                .get("workspaceId").asText();
        var first = body(submit(id, "a", "EXIT_7").andExpect(status().isOk()));
        submit(id, "b", "ROUND_EACH").andExpect(status().isGone());
        assertThat(body(submit(id, "a", "EXIT_7"))).isEqualTo(first);
        submit(id, "a", "ROUND_EACH").andExpect(status().isConflict());
        mvc.perform(get("/workspaces/{id}", id)).andExpect(jsonPath("$.state").value("RELEASED"));
        mvc.perform(post("/workspaces/{id}/renew", id)).andExpect(status().isGone());
        mvc.perform(post("/workspaces?mode=unknown")).andExpect(status().isBadRequest());
    }

    @Test
    void processFailureHasNoStaleReportAndReleasePreservesHistory() throws Exception {
        String id = create();
        submit(id, "a", "BALANCE_LAST").andExpect(status().isOk());
        var failure = body(submit(id, "b", "EXIT_7").andExpect(status().isOk())
                .andExpect(jsonPath("$.exitCode").value(7)));
        assertThat(failure.path("report").isNull()).isTrue();
        assertThat(body(submit(id, "b", "EXIT_7"))).isEqualTo(failure);
        submit(id, "c", "ROUND_EACH").andExpect(jsonPath("$.exitCode").value(0));
        mvc.perform(delete("/workspaces/{id}", id)).andExpect(status().isNoContent());
        mvc.perform(delete("/workspaces/{id}", id)).andExpect(status().isNoContent());
        submit(id, "d", "ROUND_EACH").andExpect(status().isGone());
        mvc.perform(get("/workspaces/{id}/runs", id)).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void failedAssertionIsRecordedAndRetryIsNotARetest() throws Exception {
        String id = create();
        var first = body(submit(id, "a", "ROUND_EACH").andExpect(status().isOk())
                .andExpect(jsonPath("$.report.passed").value(false))
                .andExpect(jsonPath("$.report.actual").value(0.09)));
        assertThat(body(submit(id, "a", "ROUND_EACH"))).isEqualTo(first);
        submit(id, "a", "BALANCE_LAST").andExpect(status().isConflict());

        var second = body(submit(id, "b", "BALANCE_LAST").andExpect(status().isOk())
                .andExpect(jsonPath("$.report.passed").value(true))
                .andExpect(jsonPath("$.report.amounts[2]").value(0.04))
                .andExpect(jsonPath("$.report.actual").value(0.10)));
        assertThat(second.get("runId")).isNotEqualTo(first.get("runId"));
        var history = body(mvc.perform(get("/workspaces/{id}/runs", id)).andExpect(status().isOk()));
        assertThat(history).containsExactly(first, second);
    }

    @Test
    void keyIsScopedToOneWorkspace() throws Exception {
        String a = create();
        String b = create();
        submit(a, "one", "ROUND_EACH").andExpect(status().isOk());
        mvc.perform(get("/workspaces/{id}/runs", b)).andExpect(jsonPath("$").isEmpty());
        submit(b, "one", "BALANCE_LAST").andExpect(status().isOk());
    }

    @Test
    void unknownWorkspacesAndInvalidInputsDoNotExecute() throws Exception {
        submit(UUID.randomUUID().toString(), "a", "ROUND_EACH").andExpect(status().isNotFound());
        String id = create();
        submit(id, " ", "ROUND_EACH").andExpect(status().isBadRequest());
        submit(id, "a", "UNKNOWN").andExpect(status().isBadRequest());
        mvc.perform(post("/workspaces/{id}/runs", id).contentType(APPLICATION_JSON)
                .content("{\"requestId\":\"a\",\"scenario\":\"ROUND_EACH\",\"code\":\"noop\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/workspaces/{id}/runs", id)).andExpect(jsonPath("$").isEmpty());
    }
}
