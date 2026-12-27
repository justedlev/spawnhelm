package io.github.justedlev.spawnkeeper.server;

import java.time.Duration;

/**
 * Technical settings that are the same for all servers.
 *
 * @param saveTimeout       how long a running server may take to save its world before a backup
 * @param automaticRestarts how often in a row a crashed server is restarted
 * @param stableUptime      after this time without a crash, the automatic restarts are counted from the beginning
 * @param consoleLines      how many lines of the console are kept
 */
public record ServerSettings(
        Duration saveTimeout,
        int automaticRestarts,
        Duration stableUptime,
        int consoleLines
) {
}
