package io.github.justedlev.spawnkeeper.ui;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackgroundTest {

    /**
     * Stands in for the JavaFX thread, which the tests do not start.
     */
    private final BlockingQueue<Runnable> interfaceThread = new LinkedBlockingQueue<>();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Background background = new Background(workers, interfaceThread::add);

    @AfterEach
    void endThreads() {
        workers.shutdownNow();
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
                    failure, outcome(() -> {
                        if (failure instanceof Error error) {
                            throw error;
                        }
                        throw (Exception) failure;
                    })
            );
        }
    }

    @Test
    void refusesWorkAfterItsThreadsWereShutDown() {
        workers.shutdown();
        Future<?> refused = background.run(
                () -> {
                    throw new AssertionError("The work has begun");
                }, result -> {
                }, error -> {
                }
        );
        assertTrue(refused.isCancelled());
        assertTrue(interfaceThread.isEmpty());
    }

    private Object outcome(Callable<Object> work) throws InterruptedException {
        Object[] outcome = new Object[1];
        background.run(work, result -> outcome[0] = result, error -> outcome[0] = error);
        Runnable report = interfaceThread.poll(10, TimeUnit.SECONDS);
        assertNotNull(report, "Nothing was reported");
        report.run();
        return outcome[0];
    }
}
