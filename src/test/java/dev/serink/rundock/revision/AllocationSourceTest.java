package dev.serink.rundock.revision;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class AllocationSourceTest {
    @Test
    void onlyBoundedArithmeticCanReplaceLastAmount() {
        assertThat(AllocationSource.render("total - (share + share)")).contains("return [share, share, total - (share + share)]");
        for (String invalid : new String[]{"", "total ** 9", "other", "share()", "1\npass", "(total", "share share",
                "1.1", "10", "total +", "share".repeat(200), "total / 0"}) {
            assertThatThrownBy(() -> AllocationSource.render(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
