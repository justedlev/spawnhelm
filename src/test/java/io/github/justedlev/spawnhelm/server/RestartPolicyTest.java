package io.github.justedlev.spawnhelm.server;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestartPolicyTest {

    private static final Duration STABLE = Duration.ofMinutes(10);
    private static final Duration SHORT = Duration.ofSeconds(5);

    private final RestartPolicy policy = new RestartPolicy(2, STABLE);

    private void reachLimit() {
        assertTrue(policy.allowsRestart(SHORT));
        assertTrue(policy.allowsRestart(SHORT));
        assertFalse(policy.allowsRestart(SHORT));
    }

    @Test
    void limitsRestartsInRow() {
        reachLimit();
        assertEquals(3, policy.crashesInRow());
        assertFalse(policy.allowsRestart(SHORT));
    }

    @Test
    void countsFromBeginningAfterStableTime() {
        reachLimit();
        assertTrue(policy.allowsRestart(STABLE.plusMillis(1)));
        assertEquals(1, policy.crashesInRow());
        assertTrue(policy.allowsRestart(SHORT));
        assertFalse(policy.allowsRestart(SHORT));
    }

    @Test
    void exactLimitOfStableTimeIsNotStable() {
        reachLimit();
        assertFalse(policy.allowsRestart(STABLE));
    }

    @Test
    void countsFromBeginningAfterStartByUser() {
        reachLimit();
        policy.reset();
        reachLimit();
    }

    @Test
    void canForbidAllRestarts() {
        RestartPolicy none = new RestartPolicy(0, STABLE);
        assertFalse(none.allowsRestart(SHORT));
        assertFalse(none.allowsRestart(STABLE.multipliedBy(2)));
    }
}
