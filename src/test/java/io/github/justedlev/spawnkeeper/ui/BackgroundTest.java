package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import io.github.justedlev.spawnkeeper.ui.Background.Load;
import io.github.justedlev.spawnkeeper.ui.Background.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class BackgroundTest {

    /**
     * Both limits are the same.
     */
    private static final int LIMIT = 2;

    /**
     * Stands in for the JavaFX thread, which the tests do not start.
     */
    private final BlockingQueue<Runnable> interfaceThread = new LinkedBlockingQueue<>();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Background background = new Background(workers, interfaceThread::add);
    /**
     * What was reported, in this order.
     */
    private final List<Object> reports = new ArrayList<>();
    private final BlockingQueue<String> begun = new LinkedBlockingQueue<>();
    private final CountDownLatch finish = new CountDownLatch(1);

    @AfterEach
    void endThreads() throws InterruptedException {
        finish.countDown();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void returnsResult() throws InterruptedException {
        submit(Load.LIGHT, () -> "done");
        report();
        assertEquals(List.of("done"), reports);
    }

    @Test
    void reportsEveryFailure() throws InterruptedException {
        for (Throwable failure : new Throwable[]{
                new IOException(), new IllegalStateException(), new OutOfMemoryError(), new NoClassDefFoundError()}) {
            submit(
                    Load.FILES, () -> {
                        if (failure instanceof Error error) {
                            throw error;
                        }
                        throw (Exception) failure;
                    }
            );
            report();
            assertSame(failure, reports.getLast());
        }
        assertEquals(4, reports.size());
    }

    @ParameterizedTest
    @EnumSource(names = {"FILES", "DOWNLOADS"})
    void limitsHeavyWork(Load load) throws InterruptedException {
        occupy(load);
        Task third = submit(load, () -> begin("third"));
        Task fourth = submit(load, () -> begin("fourth"));
        assertTrue(third.isWaiting() && fourth.isWaiting() && background.hasWaiting());
        assertTrue(begun.isEmpty());

        // Neither short work nor the other limit is affected.
        Load other = load == Load.FILES ? Load.DOWNLOADS : Load.FILES;
        for (Load free : List.of(Load.LIGHT, other)) {
            submit(free, () -> begin(free.name()));
            assertEquals(free.name(), begun.take());
            report();
        }
        assertEquals(List.of("LIGHT", other.name()), reports);
        assertTrue(third.isWaiting() && fourth.isWaiting() && begun.isEmpty());

        finish.countDown();
        for (int i = 0; i < LIMIT + 2; i++) {
            report();
        }
        assertTrue(reports.containsAll(List.of("third", "fourth")));
        assertFalse(third.isWaiting() || fourth.isWaiting() || background.hasWaiting());
    }

    @Test
    void waitingWorkBeginsInOrder() throws InterruptedException {
        CountDownLatch first = new CountDownLatch(1);
        submit(Load.FILES, () -> await(first));
        submit(Load.FILES, () -> await(finish));
        for (String name : List.of("a", "b", "c")) {
            submit(Load.FILES, () -> begin(name));
        }
        // One place is free, so they run one after another.
        first.countDown();
        for (String name : List.of("a", "b", "c")) {
            assertEquals(name, begun.take());
        }
    }

    @Test
    void failedWorkFreesItsPlace() throws InterruptedException {
        for (int i = 0; i < 3 * LIMIT; i++) {
            submit(
                    Load.FILES, () -> {
                        throw new OutOfMemoryError();
                    }
            );
        }
        for (int i = 0; i < 3 * LIMIT; i++) {
            report();
        }
        submit(Load.FILES, () -> begin("next"));
        assertEquals("next", begun.take());
    }

    @Test
    void canceledWaitingWorkNeverBegins() throws InterruptedException {
        occupy(Load.FILES);
        Task canceled = submit(Load.FILES, () -> begin("canceled"));
        Task next = submit(Load.FILES, () -> begin("next"));
        assertTrue(canceled.cancelWaiting());
        assertTrue(canceled.isCanceled());
        assertFalse(canceled.isWaiting() || canceled.cancelWaiting());
        report();
        assertEquals(List.of("canceled work ended"), reports);
        assertTrue(next.isWaiting());

        finish.countDown();
        assertEquals("next", begun.take());
        for (int i = 0; i < LIMIT + 1; i++) {
            report();
        }
        assertTrue(begun.isEmpty());
        assertEquals(1, reports.stream().filter("canceled work ended"::equals).count());
    }

    @Test
    void cancelsAllWaitingWork() throws InterruptedException {
        occupy(Load.FILES);
        occupy(Load.DOWNLOADS);
        submit(Load.FILES, () -> begin("file"));
        submit(Load.DOWNLOADS, () -> begin("download"));
        background.cancelWaiting();
        assertFalse(background.hasWaiting());
        report();
        report();
        assertEquals(List.of("canceled work ended", "canceled work ended"), reports);
    }

    @Test
    void cancellationInterruptsWork() throws InterruptedException {
        CountDownLatch undone = new CountDownLatch(1);
        Task task = submit(
                Load.FILES, () -> {
                    begun.add("work");
                    try {
                        return new CountDownLatch(1).await(1, TimeUnit.HOURS);
                    } catch (InterruptedException e) {
                        begun.add("interrupted");
                        undone.await();
                        throw e;
                    }
                }
        );
        assertEquals("work", begun.take());
        assertFalse(task.cancelWaiting() || task.isCanceled());
        task.cancel();
        assertEquals("interrupted", begun.take());
        // It is still undoing its changes, so its place is not free, and nobody is told that it has ended.
        submit(Load.FILES, () -> await(finish));
        assertTrue(submit(Load.FILES, () -> "next").isWaiting());
        assertTrue(interfaceThread.isEmpty());

        undone.countDown();
        report();
        report();
        assertEquals(2, reports.size());
        assertTrue(reports.containsAll(List.of("canceled work ended", "next")));
    }

    /**
     * Also if the work does not notice the cancellation, or has already ended when it comes.
     */
    @Test
    void canceledWorkIsNeverSuccess() throws InterruptedException {
        CountDownLatch end = new CountDownLatch(1);
        Task ignoring = submit(
                Load.LIGHT, () -> {
                    begun.add("work");
                    while (end.getCount() > 0) {
                        Thread.onSpinWait();
                    }
                    return "success";
                }
        );
        begun.take();
        ignoring.cancel();
        end.countDown();
        report();

        Task ended = submit(Load.LIGHT, () -> "success");
        Runnable report = interfaceThread.take();
        ended.cancel();
        report.run();
        assertEquals(List.of("canceled work ended", "canceled work ended"), reports);
    }

    /**
     * The threads are used again.
     */
    @Test
    void interruptionReachesNoOtherWork() throws InterruptedException {
        ExecutorService single = Executors.newSingleThreadExecutor();
        try {
            Background shared = new Background(single, interfaceThread::add);
            for (int i = 0; i < 200; i++) {
                Task task = shared.run(() -> begin("work"), reports::add, reports::add);
                begun.take();
                task.cancel();
                shared.run(Thread::interrupted, reports::add, reports::add);
                report();
                report();
            }
            assertEquals(200, reports.size());
            assertFalse(reports.contains(true));
        } finally {
            single.shutdownNow();
        }
    }

    @Test
    void refusesWorkAfterItsThreadsWereShutDown() {
        workers.shutdown();
        for (Load load : Load.values()) {
            Task refused = submit(load, () -> begin("refused"));
            assertTrue(refused.isCanceled());
            assertFalse(refused.isWaiting());
        }
        assertTrue(interfaceThread.isEmpty());
        assertTrue(begun.isEmpty());
    }

    @Test
    void waitingWorkDoesNotBeginDuringShutdown() throws InterruptedException {
        occupy(Load.FILES);
        List<Task> waiting = List.of(
                submit(Load.FILES, () -> begin("first")), submit(Load.FILES, () -> begin("second"))
        );
        workers.shutdown();
        assertTrue(submit(Load.FILES, () -> begin("late")).isCanceled());
        // Work that has begun still ends normally, and is reported.
        finish.countDown();
        for (int i = 0; i < LIMIT; i++) {
            report();
        }
        assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(List.of("finished", "finished"), reports);
        assertTrue(waiting.stream().allMatch(Task::isCanceled));
        assertFalse(background.hasWaiting());
        assertTrue(interfaceThread.isEmpty() && begun.isEmpty());
    }

    @Test
    void findsWaitingWorkOfServer(@TempDir Path directory) throws Exception {
        ServerManager manager = new ServerManager(AppStorage.inHome(directory), Configuration.defaults().servers());
        Path jar = Files.createFile(Files.createDirectory(directory.resolve("first")).resolve("server.jar"));
        Server server = manager.add(ProfileFactory.create("First", jar));
        occupy(Load.FILES);
        submit(Load.FILES, () -> "other");
        assertEquals(Optional.empty(), background.waiting(Load.FILES, server));
        Task task = background.run(Load.FILES, server, () -> "done", reports::add, reports::add);
        assertEquals(Optional.of(task), background.waiting(Load.FILES, server));
        assertEquals(Optional.empty(), background.waiting(Load.DOWNLOADS, server));
        task.cancel();
        assertEquals(Optional.empty(), background.waiting(Load.FILES, server));
    }

    private void occupy(Load load) throws InterruptedException {
        for (int i = 0; i < LIMIT; i++) {
            Task task = submit(
                    load, () -> {
                        begun.add("occupied");
                        return await(finish);
                    }
            );
            assertFalse(task.isWaiting());
            assertEquals("occupied", begun.take());
        }
    }

    private static String await(CountDownLatch latch) throws InterruptedException {
        latch.await();
        return "finished";
    }

    private String begin(String name) {
        begun.add(name);
        return name;
    }

    private Task submit(Load load, Callable<Object> work) {
        Task task = background.run(load, null, work, reports::add, reports::add);
        task.onCanceled(() -> reports.add("canceled work ended"));
        return task;
    }

    private void report() throws InterruptedException {
        Runnable report = interfaceThread.poll(10, TimeUnit.SECONDS);
        assertNotNull(report, "Nothing was reported");
        report.run();
    }
}
