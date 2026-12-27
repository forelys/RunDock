package dev.serink.rundock.workspace;

import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.revision.OrderProject;
import dev.serink.rundock.execution.ExecutionDispatcher;
import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.revision.RevisionStore;
import dev.serink.rundock.runtime.TestRunner;

import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import dev.serink.rundock.runtime.TestRunner.Scenario;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class WorkspaceService {
    static final class InvalidVersion extends RuntimeException {}
    static final class Missing extends RuntimeException {}
    static final class Unsupported extends RuntimeException {}
    record SubmissionResult(boolean pending, Object body) {}

    record Created(UUID workspaceId, boolean warmHit, long lockUs, long provisionUs) {}
    record Submission(String requestId, Scenario scenario, Integer sourceVersion) {}
    record ProjectPatch(String requestId, Integer baseVersion, List<OrderProject.Edit> edits) {}
    record Patch(String requestId, Integer baseVersion, String expression) {}

    private final Map<UUID, Workspace> workspaces = new ConcurrentHashMap<>();
    private final TestRunner runner;

    private final InstantSource clock;

    private final Optional<ExecutionDispatcher> dispatcher;
    private final Optional<ResourceJournal> journal;

    WorkspaceService(TestRunner runner, InstantSource clock, Optional<ExecutionDispatcher> dispatcher,
                        Optional<ResourceJournal> journal) {
        this.journal = journal;
        journal.ifPresent(j -> j.reconcile(workspaces));
        this.dispatcher = dispatcher;
        this.runner = runner;
        this.clock = clock;
    }


    @jakarta.annotation.PostConstruct
    void startPool() { journal.ifPresent(ResourceJournal::startPool); }

    Created create(Workspace.Mode mode) { return create(mode, Exercise.ALLOCATION); }

    Created create(Workspace.Mode mode, Exercise exercise) { return create(mode,exercise,null); }

    Created create(Workspace.Mode mode, Exercise exercise, String owner) {
        if (exercise != Exercise.ALLOCATION && journal.isEmpty()) throw new Unsupported();
        UUID id = UUID.randomUUID();
        if (journal.isPresent()) return journal.get().allocate(workspaces,id,mode,exercise,owner,System.nanoTime());
        workspaces.put(id, new Workspace(id,runner,mode,clock));
        return new Created(id,false,0,0);
    }

    Workspace.Status status(UUID id) { return find(id).status(); }
    Workspace.Status renew(UUID id) { return find(id).renew(); }
    void release(UUID id) { find(id).release(); }

    record Capacity(ResourceJournal.Inventory environments, ExecutionDispatcher.Usage executions) {}

    Capacity capacity() {
        return new Capacity(journal.orElseThrow(Unsupported::new).inventory(), dispatcher.orElseThrow().usage());
    }

    @Scheduled(fixedDelay = 1000)
    void sweep() {
        workspaces.forEach((id, workspace) -> {
            try {
                workspace.reap(workspace.status());
            } catch (TestRunner.Unavailable e) {
                LoggerFactory.getLogger(WorkspaceService.class).warn("Cleanup pending {} {}", id, e.getMessage());
            }
        });
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    void retryUnresolved() {
        journal.ifPresent(j -> j.reconcile(workspaces));
    }

    SubmissionResult submit(UUID id, Submission body) {
        var workspace = find(id);
        if (body.sourceVersion() != null && journal.isEmpty()) throw new InvalidVersion();
        if (dispatcher.isEmpty()) {
            return new SubmissionResult(false, workspace.submit(body.requestId(), body.scenario()));
        }
        var entry = dispatcher.get().submit(id, workspace, body.requestId(), body.scenario(), body.sourceVersion());
        return new SubmissionResult(entry.pending(), entry);
    }

    List<?> history(UUID id) {
        if (dispatcher.isEmpty()) return find(id).history();
        var rows = dispatcher.get().history(id);
        if (rows.isEmpty()) find(id);
        return rows;
    }

    ExecutionStore.Execution cancel(UUID id, UUID runId) {
        var result = dispatcher.orElseThrow(Unsupported::new).cancel(find(id), id, runId, false);
        if (result == null) throw new Missing();
        return result;
    }

    private RevisionStore revisions() { return journal.orElseThrow(Unsupported::new).revisions(); }

    RevisionStore.Source source(UUID id) {
        find(id).requireIdle();
        return revisions().read(id);
    }

    RevisionStore.Source edit(UUID id, ProjectPatch body) {
        var workspace = find(id);
        workspace.requireIdle();
        return workspace.edit(revisions(), body);
    }

    RevisionStore.Source patch(UUID id, Patch body) {
        var workspace = find(id);
        workspace.requireIdle();
        return workspace.patch(revisions(), body.requestId(), body.baseVersion(), body.expression());
    }

    RevisionStore.Source freeze(UUID id, int version) {
        var workspace = find(id);
        workspace.requireIdle();
        return workspace.freeze(revisions(), version);
    }

    private Workspace find(UUID id) {
        Workspace workspace = workspaces.get(id);
        if (workspace == null) throw new Missing();
        return workspace;
    }
}
