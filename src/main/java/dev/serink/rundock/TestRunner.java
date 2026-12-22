package dev.serink.rundock;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** 执行器只负责跑一次用例。是否需要执行，由工作区判断。 */
public interface TestRunner {
    enum Scenario { ROUND_EACH, BALANCE_LAST }

    record Report(List<BigDecimal> amounts, BigDecimal expected, BigDecimal actual) {
        public Report {
            amounts = List.copyOf(amounts);
        }

        public boolean isPassed() {
            return expected.compareTo(actual) == 0;
        }
    }

    Report execute(UUID workspaceId, Scenario scenario);
}
