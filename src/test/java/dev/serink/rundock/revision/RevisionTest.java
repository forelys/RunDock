package dev.serink.rundock.revision;

import dev.serink.rundock.execution.ExecutionStore;

import java.util.UUID;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
    void replayEarlierBatchAfterAnotherEditAndFreeze() {
        UUID id = UUID.randomUUID();
        var db = store.database();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            db.update("""
                    INSERT INTO rundock_workspace(workspace_id,attempt_id,mode_name,exercise,phase,maximum_ms)
                    VALUES(?,?,'MULTI','ORDER_PROJECT','READY',0)
                    """, id.toString(), UUID.randomUUID().toString());
            var revisions = new RevisionStore(db);
            var price = java.util.List.of(new OrderProject.Edit("pricing.py","subtotal - coupon","max(0, subtotal - coupon)"));
            var refund = java.util.List.of(new OrderProject.Edit("refund.py","paid // quantity * returned","paid * returned // quantity"));
            assertThatIllegalArgumentException().isThrownBy(() -> revisions.apply(id,"x",0,"True"));
            var first = revisions.edit(id,"one",0,price);
            var last = revisions.edit(id,"two",1,refund);
            assertThat(OrderProject.changes(last.files())).hasSize(2);
            assertThat(new RevisionStore(db).freeze(id,2)).isEqualTo(last);
            assertThat(revisions.edit(id,"one",0,price)).isEqualTo(first);
            assertThat(revisions.read(id)).isEqualTo(last);
        });
    }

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
