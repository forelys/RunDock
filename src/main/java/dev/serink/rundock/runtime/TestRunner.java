package dev.serink.rundock.runtime;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** 生命周期由工作区驱动。本地样例无需分配资源。 */
public interface TestRunner {
    enum Scenario { ROUND_EACH, BALANCE_LAST, EXIT_7, SLOW, PUBLIC_V1 }

    default Report testSource(String code) { throw new Unavailable("Source tests require Docker"); }

    default void requestStop(UUID workspaceId) {}

    final class SampleExited extends RuntimeException {}
    final class Unavailable extends RuntimeException {
        public Unavailable(String stage) { super(stage); }
    }

    default void open(UUID workspaceId) {}
    default void release(UUID workspaceId) {}

    record EventResult(boolean expected, boolean actual) {}

    record ProjectResult(int tests, int failed, String summary,
                         Long initUs, Long prepareUs, Long pytestUs, Long queueUs, Long execUs) {}

    record Report(List<BigDecimal> amounts, BigDecimal expected, BigDecimal actual,
                  BigDecimal previousActual, EventResult event, ProjectResult project) {
        public Report(List<BigDecimal> amounts, BigDecimal expected, BigDecimal actual, BigDecimal previousActual) {
            this(amounts, expected, actual, previousActual, null, null);
        }

        public Report {
            amounts = List.copyOf(amounts);
        }

        public Report timed(long queueUs, long execUs) {
            if (project == null) return this;
            return new Report(amounts,expected,actual,previousActual,event,
                    new ProjectResult(project.tests(),project.failed(),project.summary(),project.initUs(),
                            project.prepareUs(),project.pytestUs(),queueUs,execUs));
        }

        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public boolean isPassed() {
            if (project != null) return project.tests() > 0 && project.failed() == 0;
            if (event != null) return event.expected() == event.actual();
            return expected.compareTo(actual) == 0;
        }
    }

    Report execute(UUID workspaceId, Scenario scenario);
}
