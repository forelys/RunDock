package dev.serink.rundock;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import dev.serink.rundock.TestRunner.Scenario;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/workspaces")
class WorkspaceController {
    record Created(UUID workspaceId) {}
    record Submission(String requestId, Scenario scenario) {}

    private final Map<UUID, Workspace> workspaces = new ConcurrentHashMap<>();
    private final TestRunner runner;

    WorkspaceController(TestRunner runner) {
        this.runner = runner;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Created create() {
        UUID id = UUID.randomUUID();
        workspaces.put(id, new Workspace(id, runner));
        return new Created(id);
    }

    @PostMapping("/{id}/runs")
    Workspace.Run submit(@PathVariable UUID id, @RequestBody Submission body) {
        if (body.requestId() == null || !body.requestId().matches("[a-zA-Z0-9_-]{1,64}")
                || body.scenario() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid requestId or scenario");
        }
        return find(id).submit(body.requestId(), body.scenario());
    }

    @GetMapping("/{id}/runs")
    List<Workspace.Run> history(@PathVariable UUID id) {
        return find(id).history();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@PathVariable UUID id) {
        find(id).release();
    }

    @ExceptionHandler(Workspace.Released.class)
    ProblemDetail released() {
        return ProblemDetail.forStatus(HttpStatus.GONE);
    }

    @ExceptionHandler(TestRunner.Unavailable.class)
    ProblemDetail unavailable(TestRunner.Unavailable error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, error.getMessage());
    }

    private Workspace find(UUID id) {
        Workspace workspace = workspaces.get(id);
        if (workspace == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found");
        }
        return workspace;
    }

    @ExceptionHandler(Workspace.RequestConflict.class)
    ProblemDetail conflict() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "This requestId was already used for a different scenario. Use a new requestId.");
    }
}
