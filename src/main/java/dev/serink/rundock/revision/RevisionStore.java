package dev.serink.rundock.revision;

import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

public final class RevisionStore {
    public static final class Conflict extends RuntimeException {}
    public record Source(int version, String expression, String code) {}
    private final JdbcTemplate db;

    public RevisionStore(JdbcTemplate db) { this.db = db; }

    private Source source(int version, String expression) {
        return new Source(version, expression, AllocationSource.render(expression));
    }

    public Source read(UUID id) {
        return db.query("""
                SELECT revision,expr FROM rundock_patch WHERE workspace_id=? ORDER BY revision DESC LIMIT 1
                """, (rs, n) -> source(rs.getInt(1), rs.getString(2)), id.toString())
                .stream().findFirst().orElseGet(() -> source(0, "share"));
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
        var prior = db.query("SELECT revision,expr FROM rundock_patch WHERE workspace_id=? AND request_id=?",
                (rs,n) -> source(rs.getInt(1),rs.getString(2)), id.toString(), key);
        if (!prior.isEmpty()) {
            var first = prior.getFirst();
            if (base != first.version - 1 || !first.expression.equals(expr)) throw new Conflict();
            return first;
        }
        requireCurrent(id, base);
        var next = source(base + 1, expr);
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
