package io.github.justedlev.spawnhelm.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class BackgroundTest {

    /**
     * Stands in for the JavaFX thread, which the tests do not start.
     */
    private final BlockingQueue<Runnable> interfaceThread = new LinkedBlockingQueue<>();
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Background background = new Background(workers, interfaceThread::add);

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
                }, result -> fail(), error -> fail()
        );
        begun.await();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        interfaceThread.forEach(Runnable::run);
    }

    @Test
    void refusesWorkAfterShutdown() {
        workers.shutdown();
        assertTrue(background.run(() -> fail(), result -> fail(), error -> fail()).isCancelled());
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
