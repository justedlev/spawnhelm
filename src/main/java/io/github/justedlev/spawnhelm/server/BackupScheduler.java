package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.files.Backups;
import io.github.justedlev.spawnhelm.server.AutomaticBackups.Attempt;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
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

    private final Clock clock;
    /**
     * How long to wait after a failure, so that a full disk does not cause one attempt after another.
     */
    private final Duration retryDelay;
    private final AtomicBoolean checking = new AtomicBoolean();
    /**
     * Has no thread until the start.
     */
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("backup-schedule").factory()
    );

    /**
     * Checks regularly on a thread of its own, for the first time after one interval. The time until the next check
     * begins when the previous one has ended, so checks do not pile up during a long backup. Call it only once.
     *
     * @param servers returns the current list of servers and is called for every check
     */
    public void start(Supplier<List<Server>> servers, Duration interval) {
        timer.scheduleWithFixedDelay(
                () -> tick(servers),
                interval.toNanos(),
                interval.toNanos(),
                TimeUnit.NANOSECONDS
        );
    }

    private void tick(Supplier<List<Server>> servers) {
        try {
            check(servers.get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable e) {
            // Also errors such as OutOfMemoryError: anything that leaves this method ends all later checks silently.
            LOG.error("The automatic backups could not be checked", e);
        }
    }

    /**
     * Begins no further check and no further backup. A running backup continues. Does not wait for that.
     */
    public void shutdown() {
        timer.shutdown();
    }

    /**
     * Like {@link #shutdown}, and also interrupts a running check. This would discard its backup.
     */
    public void shutdownNow() {
        timer.shutdownNow();
    }

    /**
     * Waits until the last check has ended after a shutdown.
     *
     * @return whether it has ended in time
     */
    public boolean awaitTermination(Duration limit) throws InterruptedException {
        return timer.awaitTermination(limit.toNanos(), TimeUnit.NANOSECONDS);
    }

    /**
     * Backs up the servers that are due, one after another, and returns when this is finished. Does nothing if another
     * call is still working, or after the shutdown.
     */
    void check(List<Server> servers) throws InterruptedException {
        if (!checking.compareAndSet(false, true)) {
            return;
        }
        try {
            for (Server server : servers) {
                if (timer.isShutdown()) {
                    return;
                }
                try {
                    check(server);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Throwable e) {
                    // The other servers still need their backups.
                    LOG.error(server.profile().logName() + ": the automatic backups could not be checked", e);
                }
            }
        } finally {
            checking.set(false);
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
            LOG.warn(server.profile().logName() + ": the automatic backup failed", e);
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
