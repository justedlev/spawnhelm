package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.server.Workers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@Timeout(60)
class BackgroundTest {

    /**
     * Stands in for the JavaFX thread, which the tests do not start.
     */
    private final BlockingQueue<Runnable> interfaceThread = new LinkedBlockingQueue<>();
    private final Workers workers = new Workers(new Workers.Limits(2, 1), new Workers.Limits(1, 1));
    private final Background background = new Background(workers, interfaceThread::add);
    /**
     * What was reported about heavy work, in this order.
     */
    private final List<Object> reports = new ArrayList<>();
    /**
     * Ends the work that a test has blocked.
     */
    private final CountDownLatch finish = new CountDownLatch(1);

    @AfterEach
    void endWork() throws InterruptedException {
        finish.countDown();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
    }

    @Test
    void returnsResult() throws InterruptedException {
        assertEquals("done", outcome(() -> "done"));
    }

    @Test
    void reportsEveryFailure() throws InterruptedException {
        for (Throwable failure : new Throwable[]{
                new IOException(), new IllegalStateException(), new OutOfMemoryError(), new NoClassDefFoundError()}) {
            assertSame(
                    failure,
                    outcome(() -> {
                        if (failure instanceof Error error) {
                            throw error;
                        }
                        throw (Exception) failure;
                    })
            );
        }
    }

    @Test
    void heavyWorkWaitsForItsPlace() throws InterruptedException {
        occupy();
        AtomicBoolean begun = new AtomicBoolean();
        heavy(() -> {
            begun.set(true);
            return "second";
        });
        assertEquals(List.of("waiting"), reports);
        assertFalse(begun.get());

        finish.countDown();
        awaitReports("waiting", "first", "begun", "second");
    }

    @Test
    void knowsWhetherHeavyWorkHasEnded() throws InterruptedException {
        assertFalse(background.hasHeavyWork());
        List<Boolean> seen = new ArrayList<>();
        background.runHeavy(
                () -> finish.await(10, TimeUnit.SECONDS),
                waiting -> {
                },
                result -> seen.add(background.hasHeavyWork()),
                error -> {
                },
                () -> {
                }
        );
        Background.Task<?> second = background.runHeavy(
                () -> "never",
                waiting -> {
                },
                result -> {
                },
                error -> {
                },
                () -> {
                }
        );
        assertTrue(second.cancelWaiting());
        assertTrue(background.hasHeavyWork());
        finish.countDown();
        while (seen.isEmpty()) {
            interfaceThread.take().run();
        }
        // The action for the result can already begin something that needs the end of all work.
        assertEquals(List.of(false), seen);
    }

    @Test
    void lightWorkRunsWhileHeavyWorkWaits() throws InterruptedException {
        occupy();
        heavy(() -> "second");
        assertEquals("light", outcome(() -> "light"));
    }

    /**
     * The interface learns about it later, as with any other error, so callers can store the task first.
     */
    @Test
    void refusesHeavyWorkWhenTooMuchWaits() throws InterruptedException {
        occupy();
        heavy(() -> "second");
        Future<?> refused = heavy(() -> fail("Must not run"));
        assertTrue(refused.isDone());
        assertFalse(refused.isCancelled());
        assertEquals(List.of("waiting"), reports);
        nextReport();
        assertEquals("error.background.full", assertInstanceOf(UserException.class, reports.getLast()).key());

        finish.countDown();
        awaitReports("waiting", reports.getLast(), "first", "begun", "second");
        // There is room again. It can still wait for a moment, until the thread of the last one is free.
        heavy(() -> "third");
        while (!reports.contains("third")) {
            nextReport();
        }
    }

    @Test
    void neverRunsWorkOnThreadOfCaller() throws InterruptedException {
        Thread caller = Thread.currentThread();
        assertNotSame(caller, outcome(Thread::currentThread));
        List<Thread> threads = new ArrayList<>();
        CountDownLatch begun = new CountDownLatch(2);
        for (int i = 0; i < 4; i++) {
            // Two run, one waits, and one is refused.
            background.run(
                    () -> {
                        synchronized (threads) {
                            threads.add(Thread.currentThread());
                        }
                        begun.countDown();
                        finish.await();
                        return null;
                    },
                    result -> {
                    },
                    error -> reports.add(((UserException) error).key())
            );
        }
        begun.await();
        nextReport();
        assertEquals(List.of("error.background.full"), reports);
        synchronized (threads) {
            assertEquals(2, threads.size());
            assertFalse(threads.contains(caller));
        }
    }

    @Test
    void canceledWaitingWorkNeverBeginsAndFreesItsPlace() throws InterruptedException {
        occupy();
        Future<?> canceled = heavy(() -> fail("Must not run"));
        assertTrue(canceled.cancel(true));
        heavy(() -> "next");
        assertEquals(List.of("waiting", "waiting"), reports);
        finish.countDown();
        awaitReports("waiting", "waiting", "canceled", "first", "begun", "next");
    }

    /**
     * Its files may still change until then.
     */
    @Test
    void reportsCancellationOnceWorkHasEnded() throws InterruptedException {
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        Future<?> task = heavy(() -> {
            begun.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            finish.await();
            return "ignored";
        });
        begun.await();
        assertTrue(task.cancel(true));
        interrupted.await();
        assertTrue(task.isCancelled());
        assertFalse(reports.contains("canceled"));
        finish.countDown();
        awaitReports("canceled");
    }

    /**
     * The result is already on its way to the interface thread then.
     */
    @Test
    void cancellationAfterEndHidesResult() throws Exception {
        Future<?> task = heavy(() -> "done");
        task.get();
        task.cancel(true);
        awaitReports("canceled");
    }

    @Test
    void cancelsOnlyWaitingWork() throws InterruptedException {
        Background.Task<?> running = occupy();
        assertFalse(running.cancelWaiting());
        Background.Task<?> waiting = heavy(() -> fail("Must not run"));
        assertTrue(waiting.cancelWaiting());
        assertFalse(waiting.cancelWaiting());
        finish.countDown();
        awaitReports("waiting", "canceled", "first");
        assertFalse(running.isCancelled());
        assertFalse(running.cancelWaiting());
    }

    @Test
    void interruptionDoesNotReachNextWork() throws Exception {
        CountDownLatch begun = new CountDownLatch(1);
        Thread[] threads = new Thread[2];
        Future<?> canceled = heavy(() -> {
            threads[0] = Thread.currentThread();
            begun.countDown();
            finish.await();
            return null;
        });
        begun.await();
        canceled.cancel(true);
        awaitReports("canceled");
        boolean[] interrupted = new boolean[1];
        heavy(() -> {
            threads[1] = Thread.currentThread();
            interrupted[0] = Thread.currentThread().isInterrupted();
            return "next";
        }).get();
        assertSame(threads[0], threads[1]);
        assertFalse(interrupted[0]);
    }

    /**
     * Whoever owns the thread decides what follows from an interruption, so the work must not hide it.
     */
    @Test
    void keepsInterruptStatus() throws InterruptedException {
        BlockingQueue<Boolean> interrupted = new LinkedBlockingQueue<>();
        Background observed = new Background(
                workers,
                action -> interrupted.add(Thread.currentThread().isInterrupted())
        );
        observed.run(
                () -> {
                    throw new InterruptedException();
                },
                result -> {
                },
                error -> {
                }
        );
        assertEquals(true, interrupted.poll(10, TimeUnit.SECONDS));
    }

    /**
     * The window is closing, so an error message about an interrupted download would only get in the way.
     */
    @Test
    void reportsNothingAfterShutdown() throws InterruptedException {
        CountDownLatch begun = new CountDownLatch(1);
        background.run(
                () -> {
                    begun.countDown();
                    return new CountDownLatch(1).await(1, TimeUnit.MINUTES);
                },
                result -> fail(),
                error -> fail()
        );
        begun.await();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
        interfaceThread.forEach(Runnable::run);
    }

    @Test
    void refusesWorkAfterShutdown() {
        workers.shutdown();
        assertTrue(background.run(() -> fail(), result -> fail(), error -> fail()).isCancelled());
        assertTrue(heavy(() -> fail()).isCancelled());
        interfaceThread.forEach(Runnable::run);
        assertEquals(List.of(), reports);
    }

    @Test
    void shutdownDropsWaitingWorkAndLetsRunningWorkFinish() throws Exception {
        Future<?> running = occupy();
        Future<?> waiting = heavy(() -> fail("Must not run"));
        workers.shutdown();
        assertTrue(waiting.isCancelled());
        assertFalse(running.isDone());
        finish.countDown();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
        assertSame(Future.State.SUCCESS, running.state());
        interfaceThread.forEach(Runnable::run);
        assertEquals(List.of("waiting"), reports);
    }

    /**
     * Light work can save something small, which the shutdown lets finish.
     */
    @Test
    void shutdownStillRunsLightWorkThatWaits() throws Exception {
        CountDownLatch begun = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            background.run(
                    () -> {
                        begun.countDown();
                        finish.await();
                        return null;
                    },
                    result -> {
                    },
                    error -> {
                    }
            );
        }
        begun.await();
        AtomicBoolean saved = new AtomicBoolean();
        background.run(
                () -> {
                    saved.set(true);
                    return null;
                },
                result -> {
                },
                error -> {
                }
        );
        workers.shutdown();
        finish.countDown();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
        assertTrue(saved.get());
    }

    @Test
    void interruptedShutdownCompletesTasksThatNeverBegan() throws Exception {
        CountDownLatch begun = new CountDownLatch(2);
        List<Future<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            tasks.add(background.run(
                    () -> {
                        begun.countDown();
                        return new CountDownLatch(1).await(1, TimeUnit.MINUTES);
                    },
                    result -> {
                    },
                    error -> {
                    }
            ));
        }
        begun.await();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
        assertTrue(tasks.getLast().isCancelled());
        assertTrue(tasks.stream().allMatch(Future::isDone));
    }

    /**
     * Takes the only place for heavy work.
     */
    private Background.Task<?> occupy() throws InterruptedException {
        CountDownLatch begun = new CountDownLatch(1);
        Background.Task<?> task = heavy(() -> {
            begun.countDown();
            finish.await();
            return "first";
        });
        begun.await();
        return task;
    }

    private Background.Task<?> heavy(Callable<Object> work) {
        return background.runHeavy(
                work,
                waiting -> reports.add(waiting ? "waiting" : "begun"),
                reports::add,
                reports::add,
                () -> reports.add("canceled")
        );
    }

    private void nextReport() throws InterruptedException {
        int before = reports.size();
        while (reports.size() == before) {
            Runnable report = interfaceThread.poll(10, TimeUnit.SECONDS);
            assertNotNull(report, () -> "Nothing was reported after " + reports);
            report.run();
        }
    }

    private void awaitReports(Object... expected) throws InterruptedException {
        while (reports.size() < expected.length) {
            nextReport();
        }
        assertEquals(List.of(expected), reports);
    }

    private Object outcome(Callable<Object> work) throws InterruptedException {
        List<Object> outcome = new ArrayList<>();
        background.run(work, outcome::add, outcome::add);
        while (outcome.isEmpty()) {
            Runnable report = interfaceThread.poll(10, TimeUnit.SECONDS);
            assertNotNull(report, "Nothing was reported");
            report.run();
        }
        return outcome.getFirst();
    }
}
