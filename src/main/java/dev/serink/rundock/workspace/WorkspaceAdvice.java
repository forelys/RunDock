package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionDispatcher;
import dev.serink.rundock.revision.RevisionStore;
import dev.serink.rundock.runtime.TestRunner;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class WorkspaceAdvice {
    @ExceptionHandler(ResourceJournal.Full.class)
    ProblemDetail environmentsFull() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Environment capacity exhausted");
    }

    @ExceptionHandler(Workspace.SingleUse.class)
    ProblemDetail singleUse() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Single-use workspace cannot renew");
    }

    @ExceptionHandler(RevisionStore.Conflict.class)
    ProblemDetail versionConflict() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Stale, conflicting or frozen source");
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

    @ExceptionHandler(Workspace.Released.class)
    ProblemDetail released() {
        return ProblemDetail.forStatus(HttpStatus.GONE);
    }

    @ExceptionHandler(TestRunner.Unavailable.class)
    ProblemDetail unavailable(TestRunner.Unavailable error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, error.getMessage());
    }

    @ExceptionHandler({Workspace.RequestConflict.class, ExecutionDispatcher.Conflict.class})
    ProblemDetail conflict() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "This requestId was already used for a different scenario. Use a new requestId.");
    }

    @ExceptionHandler(WorkspaceService.InvalidVersion.class)
    ProblemDetail invalidVersion() { return ProblemDetail.forStatus(HttpStatus.BAD_REQUEST); }

    @ExceptionHandler(WorkspaceService.Missing.class)
    ProblemDetail missing() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Workspace or run not found");
    }

    @ExceptionHandler(WorkspaceService.Unsupported.class)
    ProblemDetail unsupported() {
        return ProblemDetail.forStatus(HttpStatus.NOT_IMPLEMENTED);
    }
}
