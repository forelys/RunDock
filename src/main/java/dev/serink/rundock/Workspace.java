package dev.serink.rundock;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.serink.rundock.TestRunner.Report;
import dev.serink.rundock.TestRunner.Scenario;

final class Workspace {
    record Run(UUID runId, String requestId, Scenario scenario, Report report) {}

    static final class RequestConflict extends RuntimeException {}

    private final UUID id;
    private final TestRunner runner;
    private final Map<String, Run> runs = new LinkedHashMap<>();

    Workspace(UUID id, TestRunner runner) {
        this.id = id;
        this.runner = runner;
    }

    // 锁住这一个工作区的“查重 → 执行 → 保存”，不同工作区互不等待。
    // 仅用于本地短任务。接入远程执行器之前，需要将占位和执行拆开。
    synchronized Run submit(String requestId, Scenario scenario) {
        Run previous = runs.get(requestId);
        if (previous != null) {
            if (previous.scenario() != scenario) {
                throw new RequestConflict();
            }
            return previous;
        }

        Report report = runner.execute(id, scenario);
        Run run = new Run(UUID.randomUUID(), requestId, scenario, report);
        // 断言失败也是一次完整的测试，重试时同样返回已保存的报告。
        runs.put(requestId, run);
        return run;
    }

    synchronized List<Run> history() {
        return List.copyOf(runs.values());
    }
}
