package dev.serink.rundock.runtime;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Profile;

import static java.math.BigDecimal.valueOf;

/** 只运行内置的两种分摊算法，不接收代码、命令或宿主机路径。 */
@Component
@Profile("!docker")
public class LocalTestRunner implements TestRunner {
    @Override
    public Report execute(UUID workspaceId, Scenario scenario) {
        var total = new BigDecimal("0.10");
        var share = total.divide(valueOf(3), 2, RoundingMode.HALF_UP);
        var last = switch (scenario) {
            case ROUND_EACH -> share;
            case BALANCE_LAST -> total.subtract(share).subtract(share);
            case EXIT_7 -> throw new SampleExited();
            case PUBLIC_V1 -> throw new Unavailable("Source tests require Docker");
            case SLOW -> {
                try {
                    Thread.sleep(12000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Unavailable("Interrupted sample");
                }
                yield share;
            }
        };
        var amounts = List.of(share, share, last);
        var actual = amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Report(amounts, total, actual, null);
    }
}
