package dev.serink.rundock;

import java.time.InstantSource;
import java.util.Optional;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import dev.serink.rundock.TestRunner.Scenario;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
    record Submission(String requestId, Scenario scenario, Integer sourceVersion) {}
    record Patch(String requestId, Integer baseVersion, String expression) {}

    private final Map<UUID, Workspace> workspaces = new ConcurrentHashMap<>();
    private final TestRunner runner;

    private final InstantSource clock;

    private final Optional<ExecutionDispatcher> dispatcher;
    private final Optional<ResourceJournal> journal;

    WorkspaceController(TestRunner runner, InstantSource clock, Optional<ExecutionDispatcher> dispatcher,
                        Optional<ResourceJournal> journal) {
        this.journal = journal;
        journal.ifPresent(j -> j.reconcile(workspaces));
        this.dispatcher = dispatcher;
        this.runner = runner;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Created create(@RequestParam(defaultValue = "MULTI") Workspace.Mode mode) {
        UUID id = UUID.randomUUID();
        if (journal.isPresent()) journal.get().create(workspaces, id, mode);
        else workspaces.put(id, new Workspace(id, runner, mode, clock));
        return new Created(id);
    }

    @GetMapping("/{id}")
    Workspace.Status status(@PathVariable UUID id) {
        return find(id).status();
    }

    record Capacity(ResourceJournal.Inventory environments, ExecutionDispatcher.Usage executions) {}

    @GetMapping("/capacity")
    Capacity capacity() {
        return new Capacity(journal.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED)).inventory(),
                dispatcher.orElseThrow().usage());
    }

    @ExceptionHandler(ResourceJournal.Full.class)
    ProblemDetail environmentsFull() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Environment capacity exhausted");
    }

    @PostMapping("/{id}/renew")
    Workspace.Status renew(@PathVariable UUID id) {
        return find(id).renew();
    }

    @Scheduled(fixedDelay = 1000)
    void sweep() {
        workspaces.forEach((id, workspace) -> {
            try {
                workspace.reap(workspace.status());
            } catch (TestRunner.Unavailable e) {
                LoggerFactory.getLogger(WorkspaceController.class).warn("Cleanup pending {} {}", id, e.getMessage());
            }
        });
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    void retryUnresolved() {
        journal.ifPresent(j -> j.reconcile(workspaces));
    }

    @ExceptionHandler(Workspace.SingleUse.class)
    ProblemDetail singleUse() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Single-use workspace cannot renew");
    }

    @PostMapping("/{id}/runs")
    ResponseEntity<?> submit(@PathVariable UUID id, @RequestBody Submission body) {
        if (body.requestId() == null || !body.requestId().matches("[a-zA-Z0-9_-]{1,64}")
                || body.scenario() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid requestId or scenario");
        }
        var workspace = find(id);
        if ((body.scenario() == Scenario.PUBLIC_V1) != (body.sourceVersion() != null)
                || (body.sourceVersion() != null && (journal.isEmpty() || body.sourceVersion() < 0))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid source version or profile");
        }
        if (dispatcher.isEmpty()) return ResponseEntity.ok(workspace.submit(body.requestId(), body.scenario()));
        var entry = dispatcher.get().submit(id, workspace, body.requestId(), body.scenario(), body.sourceVersion());
        return ResponseEntity.status(entry.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(entry);
    }

    private RevisionStore revisions() {
        return journal.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED)).revisions();
    }

    @GetMapping("/{id}/source")
    RevisionStore.Source source(@PathVariable UUID id) {
        find(id).requireIdle();
        return revisions().read(id);
    }

    @PostMapping("/{id}/patch")
    RevisionStore.Source patch(@PathVariable UUID id, @RequestBody Patch body) {
        if (body.requestId() == null || !body.requestId().matches("[a-zA-Z0-9_-]{1,64}")
                || body.baseVersion() == null || body.baseVersion() < 0 || body.expression() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var workspace = find(id);
        workspace.requireIdle();
        try {
            return workspace.patch(revisions(), body);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid arithmetic expression");
        }
    }

    @PostMapping("/{id}/freeze")
    RevisionStore.Source freeze(@PathVariable UUID id, @RequestParam int version) {
        var workspace = find(id);
        workspace.requireIdle();
        synchronized (workspace) {
            workspace.requireIdle();
            return revisions().freeze(id, version);
        }
    }

    @ExceptionHandler(RevisionStore.Conflict.class)
    ProblemDetail versionConflict() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Stale, conflicting or frozen source");
    }

    @GetMapping("/{id}/runs")
    java.util.List<?> history(@PathVariable UUID id) {
        if (dispatcher.isPresent()) {
            var rows = dispatcher.get().history(id);
            if (rows.isEmpty()) find(id);
            return rows;
        }
        return find(id).history();
    }

    @PostMapping("/{id}/runs/{runId}/cancel")
    ResponseEntity<?> cancel(@PathVariable UUID id, @PathVariable UUID runId) {
        var service = dispatcher.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED));
        var result = service.cancel(find(id), id, runId, false);
        if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.status(result.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result);
    }

    @ExceptionHandler(Workspace.Busy.class)
    ProblemDetail busy() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Workspace already has an active run");
    }

    @ExceptionHandler(ExecutionDispatcher.Full.class)
    ProblemDetail full() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Execution queue full");
    }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ProblemDetail storage() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Execution storage unavailable");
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
