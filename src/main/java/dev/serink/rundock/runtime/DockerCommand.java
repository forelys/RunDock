package dev.serink.rundock.runtime;

public interface DockerCommand {
    SshCommand.Result run(String command, byte[] input);
}
