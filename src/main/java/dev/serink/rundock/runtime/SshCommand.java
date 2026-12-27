package dev.serink.rundock.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.springframework.core.env.Environment;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("docker & !node")
public final class SshCommand implements DockerCommand {
    public record Result(int code, String stdout) {}

    private final JSch client = new JSch();
    private final String user;
    private final String host;
    private final String password;

    public SshCommand(Environment env) throws JSchException {
        user = env.getRequiredProperty("RUNDOCK_SSH_USER");
        host = env.getRequiredProperty("RUNDOCK_SSH_HOST");
        password = env.getRequiredProperty("RUNDOCK_SSH_PASSWORD");
        client.setKnownHosts(env.getRequiredProperty("RUNDOCK_KNOWN_HOSTS"));
    }

    public Result run(String command, byte[] input) {
        return run(command, input, 15);
    }

    public Result run(String command, byte[] input, int seconds) {
        Session session = null;
        try {
            session = client.getSession(user, host);
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", "password");
            session.setPassword(password);
            session.connect(5000);
            var channel = (ChannelExec) session.openChannel("exec");
            var output = new LimitedOutput();
            channel.setCommand(command);
            channel.setInputStream(new ByteArrayInputStream(input));
            channel.setOutputStream(output);
            channel.setErrStream(OutputStream.nullOutputStream());
            channel.connect(5000);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (!channel.isClosed()) {
                if (System.nanoTime() >= deadline) throw new TestRunner.Unavailable("SSH command timed out");
                Thread.sleep(20);
            }
            if (channel.getExitStatus() < 0) throw new TestRunner.Unavailable("Missing SSH exit status");
            return new Result(channel.getExitStatus(), output.read());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TestRunner.Unavailable("SSH interrupted");
        } catch (JSchException e) {
            throw new TestRunner.Unavailable("SSH connection failed");
        } finally {
            if (session != null) session.disconnect();
        }
    }

    // 超限仍消费后续数据，避免 SSH 窗口耗尽。截断的 JSON 不能当成完整报告。
    static final class LimitedOutput extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private boolean overflow;

        @Override
        public synchronized void write(int value) {
            if (bytes.size() < 8192) bytes.write(value);
            else overflow = true;
        }

        @Override
        public synchronized void write(byte[] data, int off, int len) {
            int n = Math.min(len, 8192 - bytes.size());
            bytes.write(data, off, n);
            overflow |= n < len;
        }

        synchronized String read() {
            if (overflow) throw new TestRunner.Unavailable("SSH output too large");
            return bytes.toString(StandardCharsets.UTF_8).strip();
        }
    }
}
