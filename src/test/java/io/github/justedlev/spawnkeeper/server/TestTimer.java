package io.github.justedlev.spawnkeeper.server;

import java.time.Duration;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Runs the regular checks for automatic backups in another interval, or when a test asks for one.
 */
public final class TestTimer extends ScheduledThreadPoolExecutor {

    private final Duration interval;
    private Duration requested;
    private Runnable check;

    /**
     * Only checks when a test calls {@link #check}.
     */
    public TestTimer() {
        this(Duration.ofDays(1));
    }

    TestTimer(Duration interval) {
        super(1);
        this.interval = interval;
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) {
        check = command;
        requested = Duration.of(delay, unit.toChronoUnit());
        return super.scheduleWithFixedDelay(command, interval.toNanos(), interval.toNanos(), TimeUnit.NANOSECONDS);
    }

    /**
     * Checks now, on the thread of the timer. The result has the exception that would have ended the regular checks.
     */
    public Future<?> check() {
        return submit(check);
    }

    /**
     * The delay that the application has asked for.
     */
    Duration requested() {
        return requested;
    }
}
