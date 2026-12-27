package dev.serink.rundock.revision;

import dev.serink.rundock.execution.ExecutionStore;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "RUNDOCK_MYSQL_TEST", matches = "true")
class RevisionTest {
    @Autowired ExecutionStore store;

    @Test
    void replayBeforeVersionCheckAndFreezeCannotBeBypassed() {
        var edits = new RevisionStore(store.database());
        UUID id = UUID.randomUUID();
        assertThat(edits.read(id).version()).isZero();
        var first = edits.apply(id, "a", 0, "share + 1");
        assertThatThrownBy(() -> edits.apply(id, "b", 0, "share")).isInstanceOf(RevisionStore.Conflict.class);
        var last = edits.apply(id, "b", 1, "total - 2 * share");
        assertThat(edits.apply(id, "a", 0, "share + 1")).isEqualTo(first);
        assertThatThrownBy(() -> edits.apply(id, "a", 0, "share")).isInstanceOf(RevisionStore.Conflict.class);
        assertThat(edits.freeze(id, 2)).isEqualTo(last);
        assertThat(edits.freeze(id, 2)).isEqualTo(last);
        assertThatThrownBy(() -> edits.apply(id, "c", 2, "share")).isInstanceOf(RevisionStore.Conflict.class);
    }
}
