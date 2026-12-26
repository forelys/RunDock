package dev.serink.rundock;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.serink.rundock.TestRunner.Report;
import dev.serink.rundock.TestRunner.Scenario;

final class Workspace {
    record Run(UUID runId, String requestId, Scenario scenario, int exitCode, Report report) {}

    static final class Released extends RuntimeException {}
    private boolean closed;
    private boolean cleaned;

    static final class RequestConflict extends RuntimeException {}

    private final UUID id;
    private final TestRunner runner;
    private final Map<String, Run> runs = new LinkedHashMap<>();

    Workspace(UUID id, TestRunner runner) {
        this.id = id;
        this.runner = runner;
        runner.open(id);
    }

    synchronized void release() {
        // 清理结果未知时仍然拒绝新执行，但允许重试清理。
        closed = true;
        if (!cleaned) {
            runner.release(id);
            cleaned = true;
        }
    }

    // 同区提交串行。锁顺序为工作区 → runs，执行器运行期间不持有记录锁。
    synchronized Run submit(String requestId, Scenario scenario) {
        if (closed) throw new Released();
        Run previous;
        synchronized (runs) {
            previous = runs.get(requestId);
        }
        if (previous != null) {
            if (previous.scenario() != scenario) {
                throw new RequestConflict();
            }
            return previous;
        }

        Run run;
        try {
            Report report = runner.execute(id, scenario);
            run = new Run(UUID.randomUUID(), requestId, scenario, 0, report);
        } catch (TestRunner.SampleExited exit) {
            run = new Run(UUID.randomUUID(), requestId, scenario, 7, null);
        }
        // 断言失败也是一次完整的测试，重试时同样返回已保存的报告。
        synchronized (runs) {
            runs.put(requestId, run);
        }
        return run;
    }

    List<Run> history() {
        synchronized (runs) {
            return List.copyOf(runs.values());
        }
    }
}
