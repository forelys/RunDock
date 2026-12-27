package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import dev.serink.rundock.revision.Exercise;
import dev.serink.rundock.revision.OrderProject;
import dev.serink.rundock.revision.ProjectProgram;
import dev.serink.rundock.revision.RevisionStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("node")
@RequestMapping("/workspaces")
class AcceptanceController {
    private final ResourceJournal journal;
    private final ExecutionStore store;

    AcceptanceController(ResourceJournal journal, ExecutionStore store) {
        this.journal = journal;
        this.store = store;
    }

    record Verdict(boolean accepted, int hiddenTests, int hiddenFailed, int runs, int version) {}

    @PostMapping("/{id}/accept")
    Verdict accept(@PathVariable UUID id) throws IOException {
        var source = journal.revisions().read(id);
        if (source.exercise() != Exercise.ORDER_PROJECT || !Boolean.TRUE.equals(store.database().queryForObject("""
                SELECT EXISTS(SELECT 1 FROM rundock_workspace w JOIN rundock_freeze f
                  ON w.workspace_id=f.workspace_id
                  WHERE w.workspace_id=? AND w.phase='RELEASED' AND f.revision=?)
                """,Boolean.class,id.toString(),source.version()))) throw new RevisionStore.Conflict();
        var files = new TreeMap<>(OrderProject.rebuild(OrderProject.changes(source.files())));
        files.put("test_public.py",Files.readString(Path.of("order_hidden.py")));
        var result = journal.judge(ProjectProgram.render(files));
        return new Verdict(result.tests()==5 && result.failed()==0,result.tests(),result.failed(),
                store.history(id).size(),source.version());
    }
}
