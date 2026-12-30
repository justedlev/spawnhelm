package io.github.justedlev.spawnhelm.server;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Duration;

/**
 * Decides how often in a row a crashed server is restarted. Not thread-safe: {@link ServerProcess} uses it with its
 * lock.
 */
@RequiredArgsConstructor
final class RestartPolicy {

    @Getter
    private final int limit;
    private final Duration stableUptime;
    /**
     * The crashes without a stable time in between, also the one that was not followed by a restart.
     */
    @Getter
    private int crashesInRow;

    /**
     * Counts from the beginning, because the user has started the server.
     */
    void reset() {
        crashesInRow = 0;
    }

    /**
     * Counts a crash and returns whether the server may be restarted after it.
     *
     * @param uptime how long the server ran before the crash
     */
    boolean allowsRestart(Duration uptime) {
        boolean stable = uptime.compareTo(stableUptime) > 0;
        crashesInRow = stable ? 1 : crashesInRow + 1;
        return crashesInRow <= limit;
    }
}
