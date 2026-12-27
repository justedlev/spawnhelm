package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.server.RestartRule.Crash;
import io.github.justedlev.spawnkeeper.server.RestartRule.Decision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RestartRuleTest {

    private static final Duration STABLE = Duration.ofMinutes(10);

    private final RestartRule rule = rule(2);

    private static RestartRule rule(int limit) {
        return new RestartRule(new ServerSettings(Duration.ofMinutes(1), limit, STABLE, 100));
    }

    private static Crash after(Duration uptime) {
        return new Crash(uptime, true, false, false);
    }

    private void assertDecision(Decision decision, int restartsInRow, Crash crash) {
        assertEquals(decision, rule.decide(crash));
        assertEquals(restartsInRow, rule.restartsInRow());
    }

    @Test
    void restartsUpToLimit() {
        assertDecision(Decision.RESTART, 1, after(Duration.ZERO));
        assertDecision(Decision.RESTART, 2, after(Duration.ZERO));
        assertDecision(Decision.TOO_MANY, 3, after(Duration.ZERO));
    }

    @Test
    void limitOfZeroNeverRestarts() {
        assertEquals(Decision.TOO_MANY, rule(0).decide(after(Duration.ZERO)));
        assertEquals(Decision.TOO_MANY, rule(0).decide(after(STABLE.plusDays(1))));
    }

    @Test
    void countsFromBeginningOnlyAfterMoreThanStableTime() {
        assertDecision(Decision.RESTART, 1, after(STABLE.plusNanos(1)));
        assertDecision(Decision.RESTART, 2, after(STABLE));
        assertDecision(Decision.RESTART, 1, after(STABLE.plusNanos(1)));
        assertDecision(Decision.RESTART, 2, after(Duration.ZERO));
        assertDecision(Decision.TOO_MANY, 3, after(STABLE));
    }

    @Test
    void countsFromBeginningAfterStartByUser() {
        assertDecision(Decision.RESTART, 1, after(Duration.ZERO));
        assertDecision(Decision.RESTART, 2, after(Duration.ZERO));
        rule.reset();
        assertDecision(Decision.RESTART, 1, after(Duration.ZERO));
    }

    @ParameterizedTest
    @CsvSource({"false, false, false", "true, true, false", "true, false, true"})
    void otherCrashesDoNotCount(boolean autoRestart, boolean unsupportedJava, boolean refusing) {
        assertDecision(Decision.RESTART, 1, after(Duration.ZERO));
        for (Duration uptime : new Duration[]{Duration.ZERO, STABLE.plusDays(1)}) {
            assertDecision(Decision.NONE, 1, new Crash(uptime, autoRestart, unsupportedJava, refusing));
        }
        assertDecision(Decision.RESTART, 2, after(Duration.ZERO));
    }
}
