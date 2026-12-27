package dev.serink.rundock.revision;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static dev.serink.rundock.revision.OrderProject.*;

class OrderProjectTest {
    @Test void onlyUniqueEditsInWritableFilesAreAtomic() {
        var files = initial();
        var fix = new Edit("pricing.py", "subtotal - coupon", "max(0, subtotal - coupon)");
        assertThat(apply(files, List.of(fix)).get("pricing.py")).contains("max(");
        for (var wrong : List.of(fix, new Edit("../pricing.py","a","b"),
                new Edit("test_public.py","a","b"), new Edit("refund.py","absent","b"),
                new Edit("refund.py","paid","0"),new Edit("refund.py","return","import os"))) {
            assertThatIllegalArgumentException().isThrownBy(() -> apply(files,List.of(fix,wrong)));
            assertThat(files.get("pricing.py")).doesNotContain("max(");
        }
    }
}
