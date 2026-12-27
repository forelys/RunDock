package dev.serink.rundock.runtime;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("node")
final class LocalDockerCommand implements DockerCommand {
    // The only grouped argument is Docker's quoted --format template. Never invoke a shell.
    static java.util.List<String> arguments(String command) {
        if (!command.startsWith("docker ")) throw new IllegalArgumentException();
        var args = new java.util.ArrayList<String>();
        var parts = command.split("'",-1);
        if (parts.length % 2 == 0) throw new IllegalArgumentException();
        for (int i=0;i<parts.length;i++) {
            if ((i & 1) == 1) args.add(parts[i]);
            else if (!parts[i].isBlank()) args.addAll(java.util.List.of(parts[i].strip().split(" +")));
        }
        return args;
    }

    @Override public SshCommand.Result run(String command, byte[] input) {
        var builder = new ProcessBuilder(arguments(command)).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        builder.environment().put("PATH","/usr/bin:/bin");
        var output = new SshCommand.LimitedOutput();
        Process process = null;
        try {
            process = builder.start();
            var child = process;
            try (var io = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var read = io.submit(() -> {
                    try (var stream = child.getInputStream()) { return stream.transferTo(output); }
                });
                var write = io.submit(() -> {
                    try (var stream = child.getOutputStream()) { stream.write(input); }
                    return null;
                });
                try {
                    if (!child.waitFor(15,TimeUnit.SECONDS)) throw new TestRunner.Unavailable("Local Docker timed out");
                    read.get(2,TimeUnit.SECONDS);
                    write.get(2,TimeUnit.SECONDS);
                    return new SshCommand.Result(child.exitValue(),output.read());
                } finally {
                    if (child.isAlive()) child.destroyForcibly();
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TestRunner.Unavailable("Local Docker interrupted");
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new TestRunner.Unavailable("Local Docker command failed");
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }
}
