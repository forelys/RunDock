package dev.serink.rundock.revision;

import java.util.UUID;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

public final class RevisionStore {
    public static final class Conflict extends RuntimeException {}
    public record Source(int version, String expression, String code, Exercise exercise,
                         Map<String,String> files) {
        public String publicProgram() {
            return exercise == Exercise.ORDER_PROJECT ? ProjectProgram.render(files) : code + exercise.publicCheck();
        }
    }
    private final JdbcTemplate db;

    public RevisionStore(JdbcTemplate db) { this.db = db; }

    private Exercise exercise(UUID id) {
        return db.query("SELECT exercise FROM rundock_workspace WHERE workspace_id=?",
                (rs,n) -> Exercise.valueOf(rs.getString(1)), id.toString())
                .stream().findFirst().orElse(Exercise.ALLOCATION);
    }

    private Source source(Exercise task, int version, String expression) {
        return new Source(version, expression, task.render(expression), task, null);
    }

    public Source read(UUID id) {
        return read(id, exercise(id));
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private static String json(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException(e); }
    }

    private Source project(int version, String changed) {
        try {
            Map<String,String> files = JSON.readValue(changed, new TypeReference<>() {});
            return new Source(version, null, null, Exercise.ORDER_PROJECT, OrderProject.rebuild(files));
        } catch (JsonProcessingException e) { throw new IllegalStateException("Invalid project revision", e); }
    }

    public Source edit(UUID id, String key, int base, List<OrderProject.Edit> edits) {
        if (exercise(id) != Exercise.ORDER_PROJECT) throw new IllegalArgumentException();
        String payload = json(edits);
        var prior = db.query("SELECT revision,edits,changed_files FROM rundock_project WHERE workspace_id=? AND request_id=?",
                (rs,n) -> {
                    if (rs.getInt(1) != base + 1 || !payload.equals(rs.getString(2))) throw new Conflict();
                    return project(rs.getInt(1),rs.getString(3));
                }, id.toString(), key);
        if (!prior.isEmpty()) return prior.getFirst();
        var files = OrderProject.apply(requireCurrent(id,base).files(), edits);
        // One row commits both the receipt and the full delta relative to orders-v1.
        try {
            db.update("INSERT INTO rundock_project(workspace_id,revision,request_id,edits,changed_files) VALUES(?,?,?,?,?)",
                    id.toString(), base + 1, key, payload, json(OrderProject.changes(files)));
        } catch (DuplicateKeyException race) { throw new Conflict(); }
        return new Source(base + 1, null, null, Exercise.ORDER_PROJECT, files);
    }

    private Source read(UUID id, Exercise task) {
        if (task == Exercise.ORDER_PROJECT) {
            return db.query("SELECT revision,changed_files FROM rundock_project WHERE workspace_id=? ORDER BY revision DESC LIMIT 1",
                    (rs,n) -> project(rs.getInt(1),rs.getString(2)),id.toString())
                    .stream().findFirst().orElseGet(() -> new Source(0,null,null,task,OrderProject.initial()));
        }
        return db.query("""
                SELECT revision,expr FROM rundock_patch WHERE workspace_id=? ORDER BY revision DESC LIMIT 1
                """, (rs, n) -> source(task, rs.getInt(1), rs.getString(2)), id.toString())
                .stream().findFirst().orElseGet(() -> source(task, 0, task.initial()));
    }

    private boolean frozen(UUID id) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM rundock_freeze WHERE workspace_id=?)",
                Boolean.class, id.toString()));
    }

    public Source requireCurrent(UUID id, int version) {
        var current = read(id);
        if (current.version != version || frozen(id)) throw new Conflict();
        return current;
    }

    public Source apply(UUID id, String key, int base, String expr) {
        var task = exercise(id);
        var prior = db.query("SELECT revision,expr FROM rundock_patch WHERE workspace_id=? AND request_id=?",
                (rs,n) -> source(task, rs.getInt(1),rs.getString(2)), id.toString(), key);
        if (!prior.isEmpty()) {
            var first = prior.getFirst();
            if (base != first.version - 1 || !first.expression.equals(expr)) throw new Conflict();
            return first;
        }
        if (read(id, task).version != base || frozen(id)) throw new Conflict();
        var next = source(task, base + 1, expr);
        try {
            db.update("INSERT INTO rundock_patch(workspace_id,revision,request_id,expr) VALUES(?,?,?,?)",
                    id.toString(), next.version, key, expr);
        } catch (DuplicateKeyException race) { throw new Conflict(); }
        return next;
    }

    public Source freeze(UUID id, int version) {
        var current = read(id);
        if (current.version != version) throw new Conflict();
        if (!frozen(id)) db.update("INSERT INTO rundock_freeze(workspace_id,revision) VALUES(?,?)",
                id.toString(),version);
        return current;
    }
}
