package dev.serink.rundock.execution;

import java.util.UUID;

import dev.serink.rundock.runtime.TestRunner.Scenario;

/** 调度只依赖这些操作，工作区负责本地写入互斥与释放。 */
public interface ExecutionTarget {
    void requireIdle();
    long remainingMillis();
    void requestStop();
    ExecutionStore.Execution enqueue(ExecutionStore store, String key, Scenario scenario, Integer version);
    void runClaimed(ExecutionStore store, ExecutionStore.Execution entry);
    void abandonReservation(UUID runId);
}
