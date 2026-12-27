package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.runtime.DockerTestRunner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named="RUNDOCK_MYSQL_TEST",matches="true")
@SpringBootTest(properties="rundock.clients=alice:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa,bob:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
@AutoConfigureMockMvc
@ActiveProfiles({"mysql","docker","node"})
@org.springframework.test.annotation.DirtiesContext
class NodeAuthTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired ExecutionStore store;
    @MockitoBean DockerTestRunner docker;

    @Test void ownerOnlyIncludingHistoryAndActions() throws Exception {
        var alice = "Bearer " + "a".repeat(32);
        var bob = "Bearer " + "b".repeat(32);
        http.perform(post("/workspaces")).andExpect(status().isUnauthorized());
        http.perform(get("/workspaces/capacity").header("Authorization","Bearer wrong"))
                .andExpect(status().isUnauthorized());
        when(docker.createOwned(any(),any())).thenReturn("a".repeat(64));
        String body = http.perform(post("/workspaces").header("Authorization",alice))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var id = json.readTree(body).required("workspaceId").asText();
        var root = "/workspaces/" + id;
        assertThat(store.database().queryForObject("SELECT client_id FROM rundock_owner WHERE workspace_id=?",
                String.class,id)).isEqualTo("alice");
        for (var request : java.util.List.of(get(root),get(root+"/source"),get(root+"/files"),
                get(root+"/runs"),post(root+"/renew"),post(root+"/runs"),post(root+"/files"),
                post(root+"/patch"),post(root+"/freeze?version=0"),post(root+"/accept"),
                post(root+"/runs/"+UUID.randomUUID()+"/cancel"),delete(root))) {
            http.perform(request.header("Authorization",bob)).andExpect(status().isNotFound());
        }
        http.perform(get(root).header("Authorization",alice)).andExpect(status().isOk());
        http.perform(post(root+"/accept").header("Authorization",alice)).andExpect(status().isConflict());
        http.perform(delete(root).header("Authorization",alice)).andExpect(status().isNoContent());
        http.perform(get(root+"/runs").header("Authorization",bob)).andExpect(status().isNotFound());
        verify(docker,times(1)).removeOwned(any(),any(),any());
    }
}
