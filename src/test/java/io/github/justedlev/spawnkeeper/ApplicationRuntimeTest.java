package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Backups;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.BackupSchedule;
import io.github.justedlev.spawnkeeper.server.BlockedLaunch;
import io.github.justedlev.spawnkeeper.server.FakeServer;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerState;
import io.github.justedlev.spawnkeeper.server.TestTimer;
import io.github.justedlev.spawnkeeper.server.WorldBackup;
import io.github.justedlev.spawnkeeper.ui.Background;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JavaFX does not run here. The shutdown hook is only kept, so a test can run it like Java does.
 */
@Timeout(60)
class ApplicationRuntimeTest {

    private static final Duration LONG = Duration.ofMinutes(1);
    private static final Duration SHORT = Duration.ofMillis(200);

    @TempDir
    Path directory;

    private final List<Thread> hooks = new ArrayList<>();
    private final CountDownLatch finish = new CountDownLatch(1);
    private Startup startup;
    private ApplicationRuntime runtime;
    /**
     * Belongs to the last runtime that {@link #create(Duration, Duration)} has created, which shuts it down.
     */
    private TestTimer timer;

    @AfterEach
    void tearDown() throws Exception {
        finish.countDown();
        if (runtime != null && runtime.manager() != null) {
            runtime.manager().killAll();
            await(() -> !runtime.manager().hasUnfinishedWork());
        }
        if (runtime != null) {
            runtime.close();
            // Also after a test that did not end in time, because Windows may not delete the open file.
            startup.close();
        }
    }

    @Test
    void closesInOrder() throws Exception {
        start(LONG, LONG);
        Server running = add("running");
        Server restored = add("restored");
        startServer(running);
        CountDownLatch begun = new CountDownLatch(2);
        // Stands in for a restore. An interruption would end it with an exception.
        var work = runtime.workers().submit(() -> restored.whileStopped(() -> {
            begun.countDown();
            finish.await();
            return "restored";
        }));
        // Sees what is left when the threads are ended.
        CompletableFuture<List<Boolean>> atEnd = new CompletableFuture<>();
        runtime.workers().submit(() -> {
            begun.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                atEnd.complete(List.of(runtime.manager().hasUnfinishedWork(), isReserved()));
            }
        });
        begun.await();

        var closed = CompletableFuture.runAsync(runtime::close);
        awaitState(running, ServerState.STOPPED);
        assertEquals("error.closing", assertThrows(UserException.class, running::start).key());
        assertEquals(
                "error.closing", assertThrows(UserException.class, () -> running.whileStopped(() -> null)).key()
        );
        assertThrows(RejectedExecutionException.class, () -> runtime.workers().submit(() -> {
        }));
        assertFalse(atEnd.isDone() || closed.isDone());
        assertTrue(isReserved());

        finish.countDown();
        closed.get();
        assertEquals("restored", work.get());
        assertEquals(List.of(false, true), atEnd.get());
        assertTrue(runtime.workers().isTerminated());
        assertFalse(isReserved());
    }

    @Test
    void finishesBackupBeforeStoppingServer() throws Exception {
        start(LONG, LONG);
        Server server = add("server");
        startServer(server);
        server.process().send("ignore saves");
        var backup = CompletableFuture.supplyAsync(() -> {
            try {
                return WorldBackup.create(server);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        await(() -> log(server).contains("> save-all flush"));
        var closed = CompletableFuture.runAsync(runtime::close);
        await(() -> runtime.manager().isClosing());
        assertEquals(ServerState.RUNNING, server.process().state());
        assertFalse(closed.isDone());

        // The fake server repeats it, which confirms the save.
        server.process().send("Saved the game");
        closed.get();
        assertTrue(Files.exists(backup.get()));
        List<String> log = log(server);
        assertTrue(log.indexOf("> save-on") < log.indexOf("> stop"), log::toString);
        assertFalse(isReserved());
    }

    @Test
    void allCallersShareOneShutdown() throws Exception {
        start(LONG, LONG);
        Server server = add("server");
        startServer(server);
        hooks.getFirst().start();
        List<CompletableFuture<Void>> callers = Stream.<Runnable>of(runtime::stop, runtime::close, runtime::close)
                .map(call -> CompletableFuture.runAsync(() -> {
                    call.run();
                    assertFalse(server.process().state().isActive());
                }))
                .toList();
        for (CompletableFuture<Void> caller : callers) {
            caller.get();
        }
        hooks.getFirst().join();
        runtime.close();
        assertEquals(1, log(server).stream().filter("> stop"::equals).count());
        assertTrue(log(server).contains("[Spawnkeeper] Exit code: 0"));
        assertFalse(isReserved());
    }

    @Test
    void waitingWorkIsDroppedAtEnd() throws Exception {
        start(LONG, LONG);
        List<Server> servers = List.of(add("first"), add("second"), add("third"));
        List<String> reports = new CopyOnWriteArrayList<>();
        CountDownLatch begun = new CountDownLatch(2);
        // Runs what the interface would do on the same thread.
        Background background = new Background(runtime.workers(), Runnable::run);
        for (Server server : servers) {
            background.run(
                    Background.Load.FILES, server, () -> server.whileStopped(() -> {
                        begun.countDown();
                        finish.await();
                        return server.profile().name();
                    }), reports::add, error -> reports.add(error.toString())
            );
        }
        begun.await();
        assertFalse(servers.getLast().isBusy());
        var closed = CompletableFuture.runAsync(runtime::close);
        await(() -> runtime.workers().isShutdown());
        assertFalse(closed.isDone());
        finish.countDown();
        closed.get();
        assertEquals(List.of("first", "second"), reports.stream().sorted().toList());
        assertFalse(servers.getLast().isBusy());
        assertTrue(runtime.workers().isTerminated());
        assertFalse(isReserved());
    }

    @Test
    void normalEndLeavesNoThreads() throws Exception {
        // Threads of earlier tests can still be ending.
        Set<Thread> earlier = regularThreads().collect(Collectors.toSet());
        create(LONG, LONG, ApplicationRuntime.createTimer());
        runtime.start();
        startServer(add("server"));
        List<Thread> started = regularThreads().filter(thread -> !earlier.contains(thread)).toList();
        assertEquals(
                List.of("backup-schedule", "resource-usage", "server-input", "server-output"),
                started.stream().map(Thread::getName).sorted().toList()
        );
        Background background = new Background(runtime.workers(), Runnable::run);
        CountDownLatch begun = new CountDownLatch(1);
        // Stands in for a download, which does not end by itself.
        background.run(
                Background.Load.DOWNLOADS, null, () -> {
                    begun.countDown();
                    finish.await();
                    return null;
                }, result -> {
                }, error -> {
                }
        );
        begun.await();
        runtime.close();
        assertTrue(runtime.workers().isTerminated());
        for (Thread thread : started) {
            thread.join();
        }
    }

    /**
     * The window may still save settings, so only {@link ApplicationRuntime#close} or the end of the process may
     * release the data.
     */
    @Test
    void hookKeepsDataReserved() throws Exception {
        start(LONG, LONG);
        hooks.getFirst().start();
        hooks.getFirst().join();
        assertTrue(runtime.workers().isTerminated());
        assertTrue(isReserved());
        runtime.close();
        assertFalse(isReserved());
    }

    @Test
    void neverForcesServerThatDoesNotStop() throws Exception {
        start(LONG, SHORT);
        Server server = add("server");
        startServer(server);
        server.process().send("ignore stop");
        runtime.close();
        runtime.close();
        assertEquals(ServerState.STOPPING, server.process().state());
        assertEquals(1, log(server).stream().filter("> stop"::equals).count());
        assertTrue(isReserved());
    }

    /**
     * The process does not exist yet, but it must not be left running without its owner.
     */
    @Test
    void stopsServerWhoseLaunchIsInProgress() throws Exception {
        start(LONG, LONG);
        Server server = add("server");
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var started = runtime.workers().submit(() -> {
                server.start();
                return null;
            });
            launch.awaitReached();
            assertTrue(runtime.manager().hasUnfinishedWork());
            var closed = CompletableFuture.runAsync(runtime::close);
            awaitState(server, ServerState.STOPPING);
            assertFalse(closed.isDone());
            assertTrue(isReserved());
            launch.close();
            closed.get();
            started.get();
        }
        assertEquals(ServerState.STOPPED, server.process().state());
        assertTrue(log(server).contains("[Spawnkeeper] Exit code: 0"));
        assertTrue(runtime.workers().isTerminated());
        assertFalse(isReserved());
    }

    @Test
    void launchThatDoesNotEndKeepsDataReserved() throws Exception {
        start(LONG, SHORT);
        Server server = add("server");
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var started = runtime.workers().submit(() -> {
                server.start();
                return null;
            });
            launch.awaitReached();
            runtime.close();
            assertEquals(ServerState.STOPPING, server.process().state());
            assertTrue(isReserved());
            launch.close();
            started.get();
        }
        awaitState(server, ServerState.STOPPED);
    }

    /**
     * The limits would not hold if asking a server to stop waited until it reads its input.
     */
    @Test
    void limitsHoldWhileServerIgnoresInput() throws Exception {
        start(LONG, SHORT);
        Server blocked = add("blocked");
        Server other = add("other");
        startServer(blocked);
        startServer(other);
        blocked.process().send("ignore input");
        blocked.process().send(FakeServer.LARGE_COMMAND);
        await(() -> log(blocked).contains("Ignoring input"));
        runtime.close();
        assertEquals(ServerState.STOPPING, blocked.process().state());
        awaitState(other, ServerState.STOPPED);
        assertTrue(isReserved());
    }

    @Test
    void neverInterruptsWorkThatDoesNotEnd() throws Exception {
        start(SHORT, SHORT);
        Server running = add("running");
        Server restored = add("restored");
        startServer(running);
        CountDownLatch begun = new CountDownLatch(1);
        var work = runtime.workers().submit(() -> restored.whileStopped(() -> {
            begun.countDown();
            finish.await();
            return "restored";
        }));
        begun.await();
        runtime.close();
        assertTrue(isReserved());
        assertTrue(log(running).contains("> stop"));
        finish.countDown();
        assertEquals("restored", work.get());
    }

    @Test
    void makesNoAutomaticBackupsWhileClosing() throws Exception {
        start(LONG, LONG);
        Server server = add("server");
        runtime.manager().updateBackups(server, new BackupSchedule(1, 3));
        startServer(server);
        runtime.manager().beginClosing();
        timer.check().get();
        assertEquals(List.of(), Backups.list(server.profile().directoryPath()));

        runtime.manager().cancelClosing();
        timer.check().get();
        assertEquals(1, Backups.list(server.profile().directoryPath()).size());

        // After the shutdown has begun, a failed update cannot allow new work again.
        runtime.stop();
        runtime.manager().cancelClosing();
        assertEquals("error.closing", assertThrows(UserException.class, server::start).key());
        assertTrue(timer.isTerminated());
        assertTrue(timer.getQueue().isEmpty());
    }

    @Test
    void finishesAutomaticBackupButBeginsNoOther() throws Exception {
        start(LONG, LONG);
        Server first = addDue("first");
        Server second = addDue("second");
        Future<?> check = beginBackup(first);
        var closed = CompletableFuture.runAsync(runtime::close);
        await(() -> timer.isShutdown() && runtime.manager().isClosing());
        assertThrows(RejectedExecutionException.class, timer::check);
        // The other server stops meanwhile, and this one only after its backup.
        awaitState(second, ServerState.STOPPED);
        assertEquals(ServerState.RUNNING, first.process().state());
        assertFalse(closed.isDone());
        assertTrue(isReserved());

        first.process().send("Saved the game");
        closed.get();
        check.get();
        assertTrue(timer.isTerminated());
        assertEquals(1, backups(first));
        assertFalse(first.automaticBackups().hasProblem());
        List<String> log = log(first);
        assertTrue(log.contains("> save-on") && log.indexOf("> save-on") < log.indexOf("> stop"), log::toString);
        assertEquals(0, backups(second));
        assertFalse(log(second).contains("> save-off"));
        assertFalse(isReserved());
    }

    @Test
    void discardsAutomaticBackupThatDoesNotEnd() throws Exception {
        start(SHORT, LONG);
        Server server = addDue("server");
        Future<?> check = beginBackup(server);
        runtime.close();
        check.get();
        assertEquals(ServerState.STOPPED, server.process().state());
        assertEquals(0, backups(server));
        assertFalse(server.automaticBackups().hasProblem());
        assertTrue(timer.isTerminated());
        assertFalse(isReserved());
    }

    /**
     * For example, if an update was accepted, but cannot begin.
     */
    @Test
    void automaticBackupsContinueAfterCanceledExit() throws Exception {
        start(LONG, LONG);
        Server first = addDue("first");
        Server second = addDue("second");
        Future<?> check = beginBackup(first);
        runtime.manager().beginClosing();
        first.process().send("Saved the game");
        check.get();
        assertEquals(1, backups(first));
        assertTrue(log(first).contains("> save-on"));
        assertEquals(0, backups(second));

        runtime.manager().cancelClosing();
        timer.check().get();
        assertEquals(1, backups(first));
        assertEquals(1, backups(second));
        assertTrue(log(second).contains("> save-on"));
    }

    private Server addDue(String name) throws Exception {
        Server server = add(name);
        runtime.manager().updateBackups(server, new BackupSchedule(1, 3));
        startServer(server);
        return server;
    }

    /**
     * The backup goes on when the server has confirmed that its world is saved.
     */
    private Future<?> beginBackup(Server server) throws InterruptedException {
        server.process().send("ignore saves");
        Future<?> check = timer.check();
        await(() -> log(server).contains("> save-all flush"));
        return check;
    }

    private static int backups(Server server) throws IOException {
        return Backups.list(server.profile().directoryPath()).size();
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings.json", "servers.json", "backups.json"})
    void failedStartReleasesEverything(String damaged) throws Exception {
        Path file = Files.createDirectories(directory.resolve("home/Spawnkeeper")).resolve(damaged);
        Files.writeString(file, "damaged");
        create(LONG, LONG);
        assertThrows(IOException.class, runtime::start);
        assertReleased();
        assertEquals("damaged", Files.readString(file));
        assertEquals(List.of(), hooks);

        Files.delete(file);
        start(LONG, LONG);
        assertTrue(isReserved());
    }

    @Test
    void failureOfLastStepReleasesEverything() throws Exception {
        // Java refuses new hooks when the process already ends.
        IllegalStateException failure = new IllegalStateException("Shutdown in progress");
        startup = new Startup(storage());
        runtime = new ApplicationRuntime(
                startup, new ApplicationRuntime.Limits(LONG, LONG, LONG), hook -> {
            throw failure;
        }, ApplicationRuntime.createTimer()
        );
        long threads = regularThreads().count();
        assertSame(failure, assertThrows(IllegalStateException.class, runtime::start));
        assertReleased();
        await(() -> regularThreads().count() <= threads);
    }

    @Test
    void refusedStartEndsItsThreads() throws Exception {
        // A file in place of the folder fails on every system, also for administrators.
        Files.createDirectories(directory.resolve("home"));
        Files.writeString(directory.resolve("home/Spawnkeeper"), "file");
        create(LONG, LONG);
        assertThrows(UserException.class, runtime::start);
        assertTrue(runtime.workers().isTerminated());
        runtime.close();
        assertEquals("file", Files.readString(directory.resolve("home/Spawnkeeper")));
    }

    /**
     * For example, if JavaFX cannot start.
     */
    @Test
    void closesWithoutStart() throws Exception {
        startup = new Startup(storage());
        startup.reserve();
        runtime = new ApplicationRuntime(startup);
        assertTrue(isReserved());
        runtime.close();
        assertReleased();
    }

    private void assertReleased() throws IOException {
        assertFalse(isReserved());
        assertTrue(runtime.workers().isTerminated());
        // Nothing is left for the end of the application.
        runtime.stop();
        runtime.close();
    }

    private static Stream<Thread> regularThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> Set.of("resource-usage", "backup-schedule", "server-input", "server-output")
                        .contains(thread.getName()));
    }

    private void create(Duration work, Duration servers) {
        timer = new TestTimer();
        create(work, servers, timer);
    }

    private void create(Duration work, Duration servers, ScheduledExecutorService backups) {
        startup = new Startup(storage());
        runtime = new ApplicationRuntime(
                startup, new ApplicationRuntime.Limits(work, servers, LONG), hooks::add, backups
        );
    }

    private void start(Duration work, Duration servers) throws Exception {
        create(work, servers);
        runtime.start();
    }

    private AppStorage storage() {
        return AppStorage.inHome(directory.resolve("home"));
    }

    private Server add(String name) throws Exception {
        Path folder = Files.createDirectories(directory.resolve(name).resolve("world")).getParent();
        Files.writeString(folder.resolve("world/level.dat"), "world");
        Eula.setAccepted(folder, true);
        return runtime.manager().add(ProfileFactory.create(name, FakeServer.createJar(folder)));
    }

    private static void startServer(Server server) throws Exception {
        server.start();
        awaitState(server, ServerState.RUNNING);
    }

    private static List<String> log(Server server) {
        return server.process().log().readSince(0).lines();
    }

    /**
     * Whether the data is locked. It uses a channel of its own, because Java also refuses a second lock in the same
     * process.
     */
    private boolean isReserved() {
        Path file = directory.resolve("home/Spawnkeeper/spawnkeeper.lock");
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            return channel.tryLock() == null;
        } catch (OverlappingFileLockException e) {
            return true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitState(Server server, ServerState state) throws InterruptedException {
        await(() -> server.process().state() == state);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            Thread.sleep(20);
        }
    }
}
