package dev.serink.rundock.execution;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import static dev.serink.rundock.runtime.TestRunner.*;

@Component
@Profile("mysql")
public final class ExecutionStore {
    public enum State { QUEUED, RUNNING, FINISHED, UNKNOWN, EXPIRED, STOPPING, TIMING_OUT, CANCELLED, TIMED_OUT }
    public record Execution(UUID runId, UUID workspaceId, String requestId, Scenario scenario,
                     Integer sourceVersion, State state, Integer exitCode, Report report) {
        public boolean stopping() { return state == State.STOPPING || state == State.TIMING_OUT; }
        public boolean pending() { return state == State.QUEUED || state == State.RUNNING || stopping(); }
    }

    private final JdbcTemplate jdbc;
    public JdbcTemplate database() { return jdbc; }
    private final ObjectMapper json;

    public ExecutionStore(Environment env, ObjectMapper json) {
        var source = new DriverManagerDataSource(env.getRequiredProperty("RUNDOCK_DB_URL"),
                env.getRequiredProperty("RUNDOCK_DB_USER"), env.getRequiredProperty("RUNDOCK_DB_PASSWORD"));
        new ResourceDatabasePopulator(new ClassPathResource("executions.sql")).execute(source);
        this.jdbc = new JdbcTemplate(source);
        this.json = json;
    }

    public Execution insert(UUID id, String key, Scenario scenario) {
        return insert(id, key, scenario, null);
    }

    public Execution insert(UUID id, String key, Scenario scenario, Integer version) {
        UUID runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO rundock_execution(run_id,workspace_id,request_id,scenario,source_version,state)
                VALUES(?,?,?,?,?,'QUEUED')
                """, runId.toString(), id.toString(), key, scenario.name(), version);
        return new Execution(runId, id, key, scenario, version, State.QUEUED, null, null);
    }

    // 每条语句独立提交。查到 QUEUED 不能作为启动依据，只有更新成功才取得执行权。
    public boolean claim(UUID runId) {
        return jdbc.update("""
                UPDATE rundock_execution SET state='RUNNING' WHERE run_id=? AND state='QUEUED'
                """, runId.toString()) == 1;
    }

    public boolean requestStop(UUID id, UUID runId, boolean timeout) {
        return jdbc.update("""
                UPDATE rundock_execution SET state=IF(state='QUEUED','CANCELLED',?)
                WHERE workspace_id=? AND run_id=? AND state IN ('QUEUED','RUNNING')
                """, timeout ? "TIMING_OUT" : "STOPPING", id.toString(), runId.toString()) == 1;
    }

    public void confirmStop(UUID runId) {
        jdbc.update("""
                UPDATE rundock_execution SET state=IF(state='STOPPING','CANCELLED','TIMED_OUT')
                WHERE run_id=? AND state IN ('STOPPING','TIMING_OUT')
                """, runId.toString());
    }

    public Execution byRun(UUID id, UUID runId) {
        return jdbc.query("SELECT * FROM rundock_execution WHERE workspace_id=? AND run_id=?",
                reader(), id.toString(), runId.toString()).stream().findFirst().orElse(null);
    }

    public boolean complete(UUID runId, State state, Integer exit, Report report) {
        if (state != State.FINISHED && state != State.UNKNOWN && state != State.EXPIRED)
            throw new IllegalArgumentException();
        try {
            return jdbc.update("""
                    UPDATE rundock_execution SET state=?,exit_code=?,report=?
                    WHERE run_id=? AND state='RUNNING'
                    """, state.name(), exit, report == null ? null : json.writeValueAsString(report),
                    runId.toString()) == 1;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public Execution find(UUID id, String key) {
        return jdbc.query("SELECT * FROM rundock_execution WHERE workspace_id=? AND request_id=?",
                reader(), id.toString(), key).stream().findFirst().orElse(null);
    }

    public List<Execution> history(UUID id) {
        return jdbc.query("SELECT * FROM rundock_execution WHERE workspace_id=? ORDER BY seq",
                reader(), id.toString());
    }

    private RowMapper<Execution> reader() {
        return (rs, row) -> {
            byte[] data = rs.getBytes("report");
            try {
                return new Execution(UUID.fromString(rs.getString("run_id")),
                        UUID.fromString(rs.getString("workspace_id")), rs.getString("request_id"),
                        Scenario.valueOf(rs.getString("scenario")), rs.getObject("source_version",Integer.class),
                        State.valueOf(rs.getString("state")),
                        rs.getObject("exit_code", Integer.class), data == null ? null : json.readValue(data, Report.class));
            } catch (IOException e) {
                throw new IllegalStateException("Invalid stored report", e);
            }
        };
    }
}
