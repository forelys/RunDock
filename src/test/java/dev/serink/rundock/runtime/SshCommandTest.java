package dev.serink.rundock.runtime;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SshCommandTest {
    @Test
    void drainsExtraBytesButRejectsTruncatedOutput() {
        var output = new SshCommand.LimitedOutput();
        output.write("x".repeat(8192).getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, 8192);
        assertThat(output.read()).hasSize(8192);
        output.write('y');
        output.write(new byte[65536], 0, 65536);
        assertThatThrownBy(output::read).isInstanceOf(TestRunner.Unavailable.class);
    }
}
