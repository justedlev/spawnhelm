package io.github.justedlev.spawnhelm.server;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The threads for slow work, with separate limits for heavy and light work. They never keep the process running, and
 * end when they have nothing to do for a while.
 *
 * <p>Work must never wait for other work that is given to the same threads. If all places were taken by work that waits
 * like this, none of it would ever end.
 */
public final class Workers {

    /**
     * @param places  how much work runs at the same time
     * @param waiting how much more can wait for a place. Everything above that is refused.
     */
    public record Limits(int places, int waiting) {
    }

    /**
     * Work that occupies the disk, the processor, or the connection for long. More at once would only make each of them
     * slower. Users begin each of them by hand, so far fewer than the limit ever wait.
     */
    public static final Limits HEAVY = new Limits(4, 100);
    /**
     * Everything else. The places are only a safety net: they are so many because a drive that does not answer keeps
     * its place, and must not hold up work with other drives.
     */
    public static final Limits LIGHT = new Limits(32, 1000);

    private static final Duration IDLE = Duration.ofSeconds(30);

    private final ThreadPoolExecutor light;
    private final ThreadPoolExecutor heavy;

    public Workers() {
        this(LIGHT, HEAVY);
    }

    public Workers(Limits light, Limits heavy) {
        this.light = new Pool("background", light);
        this.heavy = new Pool("heavy-work", heavy) {
            @Override
            protected void beforeExecute(Thread thread, Runnable task) {
                super.beforeExecute(thread, task);
                // It may have left the queue at the same moment as the shutdown has begun.
                if (isShutdown()) {
                    cancel(List.of(task));
                }
            }
        };
    }

    /**
     * Never runs the work on the calling thread.
     *
     * @throws RejectedExecutionException after the shutdown has begun, or if too much work is waiting
     */
    public void run(FutureTask<?> work) {
        light.execute(work);
    }

    /**
     * Like {@link #run}, for work that has to share a small number of places.
     */
    public void runHeavy(FutureTask<?> work) {
        heavy.execute(work);
    }

    public boolean isWaiting(FutureTask<?> work) {
        return heavy.getQueue().contains(work) || light.getQueue().contains(work);
    }

    /**
     * Takes back work that has not begun, so that it never begins.
     *
     * @return whether it was still waiting
     */
    public boolean remove(FutureTask<?> work) {
        return heavy.remove(work) || light.remove(work);
    }

    /**
     * Refuses new work, and cancels heavy work that has not begun. Everything else ends by itself, also light work that
     * is still waiting, because it can save something. Does not wait for that.
     */
    public void shutdown() {
        light.shutdown();
        heavy.shutdown();
        cancel(Stream.of(heavy.getQueue().toArray(Runnable[]::new)).filter(heavy::remove).toList());
    }

    /**
     * Like {@link #shutdown}, and also interrupts what is running and cancels all work that has not begun.
     */
    public void shutdownNow() {
        cancel(light.shutdownNow());
        cancel(heavy.shutdownNow());
    }

    /**
     * Otherwise, whoever waits for this work would wait forever.
     */
    private static void cancel(List<Runnable> work) {
        work.forEach(task -> ((Future<?>) task).cancel(false));
    }

    public boolean isShutdown() {
        return light.isShutdown();
    }

    public boolean isTerminated() {
        return light.isTerminated() && heavy.isTerminated();
    }

    /**
     * Waits until all work has ended after a shutdown.
     *
     * @return whether it has ended in time
     */
    public boolean awaitTermination(Duration limit) throws InterruptedException {
        long begin = System.nanoTime();
        return light.awaitTermination(limit.toNanos(), TimeUnit.NANOSECONDS)
                && heavy.awaitTermination(limit.toNanos() - (System.nanoTime() - begin), TimeUnit.NANOSECONDS);
    }

    private static class Pool extends ThreadPoolExecutor {

        private Pool(String name, Limits limits) {
            super(
                    limits.places(),
                    limits.places(),
                    IDLE.toNanos(),
                    TimeUnit.NANOSECONDS,
                    new ArrayBlockingQueue<>(limits.waiting()),
                    Thread.ofPlatform().daemon().name(name).factory()
            );
            allowCoreThreadTimeOut(true);
        }
    }
}
