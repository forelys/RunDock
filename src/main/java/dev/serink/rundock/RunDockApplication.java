package dev.serink.rundock;

import java.time.InstantSource;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@EnableScheduling
public class RunDockApplication {
    @Bean
    InstantSource workspaceClock() {
        return InstantSource.system();
    }

    public static void main(String[] args) {
        SpringApplication.run(RunDockApplication.class, args);
    }
}
