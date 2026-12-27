package dev.serink.rundock.revision;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static dev.serink.rundock.revision.Exercise.*;

class ExerciseTest {
    @Test
    void predicatesAreBoundToOneTemplate() {
        assertThat(RESCHEDULE.render("incoming > saved")).contains("return incoming > saved");
        assertThat(DUPLICATE_REQUEST.render("request_id not in seen")).contains("return request_id not in seen");
        for (var task : new Exercise[]{RESCHEDULE, DUPLICATE_REQUEST}) {
            assertThat(task.render(task.initial())).contains("return True");
            assertThat(task.render("False")).contains("return False");
            for (String invalid : new String[]{"True\npass", "bool(True)", "share", "False #", "True; pass"})
                assertThatIllegalArgumentException().isThrownBy(() -> task.render(invalid));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> RESCHEDULE.render("request_id in seen"));
        assertThatIllegalArgumentException().isThrownBy(() -> DUPLICATE_REQUEST.render("saved < incoming"));
    }
}
