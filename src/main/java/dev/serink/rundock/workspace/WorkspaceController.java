package dev.serink.rundock.workspace;

import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.revision.RevisionStore;

import java.util.List;
import java.util.Map;
import dev.serink.rundock.revision.OrderProject;
import java.util.UUID;

import dev.serink.rundock.runtime.TestRunner.Scenario;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/workspaces")
class WorkspaceController {
    private final WorkspaceService service;

    WorkspaceController(WorkspaceService service) { this.service = service; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    WorkspaceService.Created create(@RequestParam(defaultValue = "MULTI") Workspace.Mode mode,
                                    @RequestParam(defaultValue = "ALLOCATION") Exercise exercise,
                                    @RequestAttribute(name="rundock.owner",required=false) String owner) {
        return service.create(mode, exercise, owner);
    }

    @GetMapping("/{id}")
    Workspace.Status status(@PathVariable UUID id) { return service.status(id); }

    @GetMapping("/capacity")
    WorkspaceService.Capacity capacity() { return service.capacity(); }

    @PostMapping("/{id}/renew")
    Workspace.Status renew(@PathVariable UUID id) { return service.renew(id); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@PathVariable UUID id) { service.release(id); }

    @PostMapping("/{id}/runs")
    ResponseEntity<?> submit(@PathVariable UUID id, @RequestBody WorkspaceService.Submission body) {
        validateKey(body.requestId());
        if (body.scenario() == null || (body.scenario() == Scenario.PUBLIC_V1) != (body.sourceVersion() != null)
                || (body.sourceVersion() != null && body.sourceVersion() < 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid scenario or version");
        }
        var result = service.submit(id, body);
        return ResponseEntity.status(result.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result.body());
    }

    @GetMapping("/{id}/runs")
    List<?> history(@PathVariable UUID id) { return service.history(id); }

    @PostMapping("/{id}/runs/{runId}/cancel")
    ResponseEntity<?> cancel(@PathVariable UUID id, @PathVariable UUID runId) {
        var result = service.cancel(id, runId);
        return ResponseEntity.status(result.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result);
    }

    @GetMapping("/{id}/source")
    RevisionStore.Source source(@PathVariable UUID id) { return service.source(id); }

    @GetMapping("/{id}/files")
    Map<String,?> files(@PathVariable UUID id, @RequestParam(required = false) String path) {
        var snapshot = service.source(id);
        var files = snapshot.files();
        if (files == null || (path != null && !files.containsKey(path)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown project file");
        if (path == null) return Map.of("version", snapshot.version(), "paths", files.keySet(),
                "writable", OrderProject.WRITABLE);
        return Map.of("version", snapshot.version(), "path", path, "content", files.get(path));
    }

    @PostMapping("/{id}/files")
    Map<String,?> edit(@PathVariable UUID id, @RequestBody WorkspaceService.ProjectPatch body) {
        validateKey(body.requestId());
        if (body.baseVersion() == null || body.baseVersion() < 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            var snapshot = service.edit(id,body);
            return Map.of("version", snapshot.version(), "changed", OrderProject.changes(snapshot.files()).keySet());
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid project patch");
        }
    }

    @PostMapping("/{id}/patch")
    RevisionStore.Source patch(@PathVariable UUID id, @RequestBody WorkspaceService.Patch body) {
        validateKey(body.requestId());
        if (body.baseVersion() == null || body.baseVersion() < 0 || body.expression() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            return service.patch(id, body);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid exercise expression");
        }
    }

    @PostMapping("/{id}/freeze")
    RevisionStore.Source freeze(@PathVariable UUID id, @RequestParam int version) {
        return service.freeze(id, version);
    }

    private void validateKey(String key) {
        if (key == null || !key.matches("[a-zA-Z0-9_-]{1,64}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid requestId");
    }
}
