package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.files.Backups;
import io.github.justedlev.spawnkeeper.files.SafeThrowableConverter;
import io.github.justedlev.spawnkeeper.server.AutomaticBackups.Attempt;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Makes the automatic backups that are due.
 *
 * <p>Only running servers are backed up: the world of a stopped server does not change, and equal copies would push out
 * useful ones. A backup that became due while the server or the application was not running is made once, as soon as the
 * server runs. This is the same for an interval and for set times: a backup at an unusual time is better than none, for
 * example if the computer is always off at the set time.
 *
 * <p>Servers that cannot be backed up while they run are skipped, because every attempt would fail.
 */
@Slf4j
@RequiredArgsConstructor
public final class BackupScheduler {

    /**
     * The time before the first check, and between the end of a check and the next one. A set time is accurate to the
     * minute, so there is no reason to look more often or to let users change it.
     */
    static final Duration CHECK_INTERVAL = Duration.ofSeconds(10);

    private final Clock clock;
    /**
     * How long to wait after a failure, so that a full disk does not cause one attempt after another.
     */
    private final Duration retryDelay;
    private final AtomicBoolean checking = new AtomicBoolean();
    /**
     * The last unexpected error of each server whose last check failed, so that it is not logged again by every check.
     * Only used by the call that has set {@link #checking}.
     */
    private final Map<Server, String> failures = new HashMap<>();
    /**
     * Whether the last regular check ended with an unexpected error. Only used by the timer.
     */
    private boolean failed;

    /**
     * Begins to check regularly. Whoever has created the timer also ends the checks, by shutting it down.
     *
     * <p>The delay begins at the end of a check. With a fixed rate, all checks that were missed during a long backup,
     * or on some systems while the computer was asleep, would follow at once.
     *
     * @param timer   needs only one thread
     * @param servers returns the current list of servers and is called for every check
     */
    public void start(ScheduledExecutorService timer, Supplier<List<Server>> servers) {
        timer.scheduleWithFixedDelay(
                () -> checkRegularly(servers), CHECK_INTERVAL.toNanos(), CHECK_INTERVAL.toNanos(), TimeUnit.NANOSECONDS
        );
    }

    /**
     * Never throws an exception, because the timer would then silently stop checking.
     */
    private void checkRegularly(Supplier<List<Server>> servers) {
        try {
            check(servers.get());
            failed = false;
        } catch (InterruptedException e) {
            // The timer was shut down.
            Thread.currentThread().interrupt();
        } catch (Throwable e) {
            if (!failed) {
                failed = true;
                LOG.error("The check for automatic backups failed", e);
            }
        }
    }

    /**
     * Backs up the servers that are due, one after another, and returns when this is finished. An error of one server
     * does not affect the others. Do not call it on the interface thread. Does nothing if another call still works.
     */
    public void check(List<Server> servers) throws InterruptedException {
        if (!checking.compareAndSet(false, true)) {
            return;
        }
        try {
            failures.keySet().retainAll(servers);
            for (Server server : servers) {
                try (var _ = LogScope.of(server.profile())) {
                    checkOrLog(server);
                }
            }
        } finally {
            checking.set(false);
        }
    }

    /**
     * Failed backups are kept in the server, where the window finds them. This handles all other errors.
     */
    private void checkOrLog(Server server) throws InterruptedException {
        try {
            check(server);
            failures.remove(server);
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            String failure = SafeThrowableConverter.describe(e);
            if (!failure.equals(failures.put(server, failure))) {
                LOG.error("the check for automatic backups failed", e);
            }
        }
    }

    private void check(Server server) throws InterruptedException {
        AutomaticBackups automatic = server.automaticBackups();
        if (!automatic.schedule().enabled()) {
            return;
        }
        Instant now = clock.instant();
        boolean running = server.process().state() == ServerState.RUNNING;
        boolean possible = server.process().savesOnRequest();
        if (running && !possible) {
            // It may come from another type of server that was in the same folder. No later backup would replace it.
            automatic.setResult(null);
        }
        if (server.isBusy() || !running || !possible) {
            try {
                updateLastAttempt(server, now);
            } catch (IOException e) {
                // No backup is due, so nothing has failed. The user sees the error if it is still there when one is.
            }
            return;
        }
        try {
            updateLastAttempt(server, now);
            // With the same time as the attempt below. Otherwise, a backup could seem to be older than its planned time.
            if (automatic.next(now, clock.getZone()).filter(next -> !now.isBefore(next)).isEmpty()) {
                return;
            }
            AutomaticBackups.Result result = WorldBackup.createAutomatic(server, clock);
            if (result != null) {
                automatic.setLastAttempt(new Attempt(now, null));
                automatic.setResult(result);
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Throwable e) {
            // Also errors such as OutOfMemoryError: without a record, the next check would try again at once.
            automatic.setLastAttempt(new Attempt(now, retryDelay));
            automatic.setResult(new AutomaticBackups.Result(now, null, e));
            LOG.warn("the automatic backup failed", e);
        }
    }

    /**
     * Also for servers that are not running, because the interface shows when their next backup is planned.
     */
    private void updateLastAttempt(Server server, Instant now) throws IOException {
        AutomaticBackups automatic = server.automaticBackups();
        Attempt last = automatic.lastAttempt();
        if (last == null || last.time() == null) {
            // Looks again if there was none, because the folder of a stopped server may have been missing.
            automatic.setLastAttempt(
                    new Attempt(Backups.lastAutomatic(server.profile().directoryPath(), clock), null));
        } else if (last.time().isAfter(now.plus(AutomaticBackups.CLOCK_CORRECTION))) {
            // The clock was set back. Waiting for the old time could take years.
            automatic.setLastAttempt(new Attempt(now, last.retryDelay()));
        }
    }
}
