package io.github.justedlev.spawnkeeper.server;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Duration;

/**
 * Decides whether a crashed server is restarted, and counts these restarts. It is not thread-safe: the lock of
 * {@link ServerProcess} protects it.
 */
@RequiredArgsConstructor
final class RestartRule {

    enum Decision {
        /**
         * Restarts are not possible or not wanted, so the crash does not count.
         */
        NONE,
        RESTART,
        TOO_MANY
    }

    /**
     * @param uptime          how long the process has run
     * @param autoRestart     whether the user wants restarts after a crash
     * @param unsupportedJava whether the server needs a newer Java version, so it would crash again
     * @param refusing        whether the application is closing
     */
    record Crash(Duration uptime, boolean autoRestart, boolean unsupportedJava, boolean refusing) {
    }

    private final ServerSettings settings;
    /**
     * Without a stable time in between. Also counts the crash after which there was no restart anymore.
     */
    @Getter
    private int restartsInRow;

    /**
     * Counts from the beginning, because the user has started the server.
     */
    void reset() {
        restartsInRow = 0;
    }

    Decision decide(Crash crash) {
        if (!crash.autoRestart() || crash.unsupportedJava() || crash.refusing()) {
            return Decision.NONE;
        }
        boolean stable = crash.uptime().compareTo(settings.stableUptime()) > 0;
        restartsInRow = stable ? 1 : restartsInRow + 1;
        return restartsInRow <= settings.automaticRestarts() ? Decision.RESTART : Decision.TOO_MANY;
    }
}
