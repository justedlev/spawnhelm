package io.github.justedlev.spawnhelm;

import com.sun.net.httpserver.HttpServer;
import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.Backups;
import io.github.justedlev.spawnhelm.files.DataFolder;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.ProcessGate;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.justedlev.spawnhelm.server.Workers;
import io.github.justedlev.spawnhelm.server.WorldBackup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JavaFX does not run here.
 */
@Timeout(60)
class ServerRuntimeTest {

    private static final Duration LONG = Duration.ofMinutes(1);
    private static final Duration SHORT = Duration.ofMillis(200);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-02T00:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path directory;

    /**
     * Ends the work that a test has blocked.
     */
    private final CountDownLatch finish = new CountDownLatch(1);
    private Startup startup;
    private ServerRuntime runtime;

    @AfterEach
    void tearDown() throws Exception {
        finish.countDown();
        if (runtime.manager() != null) {
            runtime.manager().killAll();
            await(() -> !runtime.manager().hasUnfinishedWork());
        }
        runtime.close();
        // Also after a test that did not end in time, because Windows cannot delete the open file.
        startup.close();
    }

    @Test
    void hangingDownloadDoesNotHoldUpExit() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        URI address = URI.create("http://" + http.getAddress().getAddress().getHostAddress() + ":"
                + http.getAddress().getPort() + "/");
        byte[] details = ("{\"downloads\": {\"server\": {\"url\": \"" + address + "server.jar\"}}}")
                .getBytes(StandardCharsets.UTF_8);
        http.createContext(
                "/details.json",
                exchange -> {
                    exchange.sendResponseHeaders(200, details.length);
                    exchange.getResponseBody().write(details);
                    exchange.close();
                }
        );
        http.createContext(
                "/server.jar",
                exchange -> {
                    // The rest never arrives.
                    exchange.sendResponseHeaders(200, 1000);
                    exchange.getResponseBody().write(1);
                    exchange.getResponseBody().flush();
                }
        );
        http.start();
        try {
            start(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
            Path folder = directory.resolve("new server");
            Future<?> download = work(() -> runtime.catalog().download(
                    new ServerSource.Version("test", true, address.resolve("details.json")),
                    null,
                    folder,
                    share -> received.countDown()
            ));
            assertTrue(received.await(15, TimeUnit.SECONDS), () -> "No download: " + download.state());
            // Without an interruption, the download would only time out after 30 seconds.
            CompletableFuture.runAsync(runtime::close).get(15, TimeUnit.SECONDS);
            assertInstanceOf(InterruptedException.class, download.exceptionNow());
            assertFalse(isReserved());
            try (Stream<Path> files = Files.list(folder)) {
                assertEquals(List.of(), files.toList());
            }
        } finally {
            http.stop(0);
        }
    }

    /**
     * For example, a drive that is not connected anymore. Java cannot interrupt every access to it.
     */
    @Test
    void waitsOnlyShortlyForWorkThatIgnoresInterruption() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, SHORT, SHORT));
        CountDownLatch begun = new CountDownLatch(1);
        work(() -> {
            begun.countDown();
            awaitFinish();
            return null;
        });
        begun.await();
        CompletableFuture.runAsync(runtime::close).get(15, TimeUnit.SECONDS);
        // It could still write, so only the end of the process releases the data.
        assertTrue(isReserved());
    }

    @Test
    void shortWriteFinishesWithoutInterruption() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, LONG, LONG));
        CountDownLatch begun = new CountDownLatch(1);
        Future<String> write = work(() -> {
            begun.countDown();
            // How long the disk needs. An interruption would end it with an exception.
            Thread.sleep(500);
            return "written";
        });
        begun.await();
        runtime.close();
        assertEquals("written", write.get());
        assertFalse(isReserved());
    }

    @Test
    void releasesDataOnlyAfterProtectedWork() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        Server running = add("running");
        Server restored = add("restored");
        startServer(running);
        CountDownLatch begun = new CountDownLatch(1);
        // Stands in for a restore. An interruption would end it with an exception.
        Future<String> work = work(() -> restored.whileStopped(() -> {
            begun.countDown();
            finish.await();
            return "restored";
        }));
        begun.await();

        CompletableFuture<Void> closed = CompletableFuture.runAsync(runtime::close);
        awaitState(running, ServerState.STOPPED);
        assertEquals("error.closing", assertThrows(UserException.class, running::start).key());
        assertEquals("error.closing", assertThrows(UserException.class, () -> add("late")).key());
        assertFalse(closed.isDone());
        assertTrue(isReserved());

        finish.countDown();
        closed.get();
        assertEquals("restored", work.get());
        assertTrue(runtime.workers().isTerminated());
        assertFalse(isReserved());
        // The refused server is not in the saved list either.
        assertEquals(2, storage().loadServers().size());
    }

    @Test
    void finishesBackupBeforeStoppingServer() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        Server server = add("server");
        startServer(server);
        server.process().send("ignore saves");
        Future<Path> backup = work(() -> WorldBackup.create(server));
        await(() -> log(server).contains("> save-all flush"));
        CompletableFuture<Void> closed = CompletableFuture.runAsync(runtime::close);
        await(() -> runtime.manager().closing());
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

    /**
     * The main thread and the shutdown hook of Java.
     */
    @Test
    void allCallersShareOneShutdown() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        Server server = add("server");
        startServer(server);
        List<CompletableFuture<Void>> callers = Stream.<Runnable>of(runtime::stop, runtime::close, runtime::close)
                .map(CompletableFuture::runAsync)
                .toList();
        for (CompletableFuture<Void> caller : callers) {
            caller.get();
            assertFalse(server.process().state().isActive());
        }
        runtime.close();
        assertEquals(1, log(server).stream().filter("> stop"::equals).count());
        assertTrue(log(server).contains("[Spawnhelm] Exit code: 0"));
        assertFalse(isReserved());
    }

    @Test
    void neverForcesServerToStop() throws Exception {
        start(new ServerRuntime.Limits(SHORT, SHORT, SHORT, SHORT));
        Server server = add("server");
        startServer(server);
        server.process().send("ignore stop");
        runtime.close();
        runtime.stop();
        assertEquals(ServerState.STOPPING, server.process().state());
        assertEquals(1, log(server).stream().filter("> stop"::equals).count());
        assertTrue(isReserved());
    }

    /**
     * With a real pipe that is full. The other server comes later in the list.
     */
    @Test
    void serverThatDoesNotReadHoldsUpNoOther() throws Exception {
        start(new ServerRuntime.Limits(SHORT, Duration.ofSeconds(5), SHORT, SHORT));
        Server blocked = add("blocked");
        Server other = add("other");
        startServer(blocked);
        startServer(other);
        blocked.process().send("block input");
        await(() -> log(blocked).contains("Input blocked"));
        blocked.process().send("x".repeat(4 << 20));
        CompletableFuture.runAsync(runtime::close).get(15, TimeUnit.SECONDS);
        assertEquals(ServerState.STOPPED, other.process().state());
        assertTrue(log(other).contains("[Spawnhelm] Exit code: 0"), log(other)::toString);
        assertEquals(ServerState.STOPPING, blocked.process().state());
        assertTrue(isReserved());
    }

    @Test
    void launchThatHasNotCreatedItsProcessIsGivenUp() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, LONG, LONG));
        Server server = add("server");
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 1)) {
            FutureTask<Void> launch = new FutureTask<>(() -> {
                server.start();
                return null;
            });
            runtime.workers().run(launch);
            gate.awaitReached();
            CompletableFuture<Void> closed = CompletableFuture.runAsync(runtime::close);
            await(() -> runtime.manager().closing());
            assertTrue(isReserved());
            gate.open();
            closed.get();
            launch.get();
            assertEquals(ServerState.STOPPED, server.process().state());
            assertEquals(Optional.empty(), server.process().lastStart());
            assertFalse(isReserved());
        }
    }

    /**
     * The end of the main thread starts the shutdown hook, which must not wait for the whole time again.
     */
    @Test
    void blockedShutdownIsAwaitedOnlyOnce() throws Exception {
        Duration limit = Duration.ofSeconds(2);
        start(new ServerRuntime.Limits(limit, limit, Duration.ZERO, Duration.ZERO));
        CountDownLatch begun = new CountDownLatch(1);
        // Like a list that is being saved to a drive that does not answer.
        Thread saving = Thread.ofPlatform().daemon().start(() -> {
            synchronized (runtime.manager()) {
                begun.countDown();
                awaitFinish();
            }
        });
        begun.await();
        long begin = System.nanoTime();
        runtime.close();
        runtime.stop();
        assertTrue(System.nanoTime() - begin < limit.multipliedBy(2).toNanos());
        assertTrue(isReserved());
        finish.countDown();
        saving.join();
    }

    @Test
    void neverInterruptsProtectedWork() throws Exception {
        start(new ServerRuntime.Limits(SHORT, SHORT, SHORT, SHORT));
        Server running = add("running");
        Server restored = add("restored");
        startServer(running);
        CountDownLatch begun = new CountDownLatch(1);
        Future<String> work = work(() -> restored.whileStopped(() -> {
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

    /**
     * Otherwise, a waiting restore could begin while the servers stop.
     */
    @Test
    void waitingHeavyWorkNeverBeginsAfterShutdownHasBegun() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        Server server = add("server");
        CountDownLatch begun = new CountDownLatch(Workers.HEAVY.places());
        List<Future<String>> running = IntStream.range(0, Workers.HEAVY.places())
                .mapToObj(i -> work(() -> {
                    begun.countDown();
                    finish.await();
                    return "done";
                }))
                .toList();
        begun.await();
        Future<String> waiting = work(() -> server.whileStopped(() -> "restored"));
        runtime.requestStop();
        assertTrue(waiting.isCancelled());
        finish.countDown();
        runtime.close();
        for (Future<String> task : running) {
            assertEquals("done", task.get());
        }
        assertFalse(server.isBusy());
        assertTrue(runtime.workers().isTerminated());
        assertFalse(isReserved());
    }

    /**
     * After a signal, the window is still open and may save the settings.
     */
    @Test
    void stopKeepsDataReserved() throws Exception {
        start(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        runtime.stop();
        assertTrue(runtime.workers().isTerminated());
        assertTrue(isReserved());
        runtime.close();
        assertFalse(isReserved());
    }

    @Test
    void makesNoAutomaticBackupsWhileClosing() throws Exception {
        startWithBackups(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        Server first = add("first");
        Server second = add("second");
        for (Server server : List.of(first, second)) {
            startServer(server);
        }
        runtime.manager().updateBackups(first, new BackupSchedule(1, 3));
        await(() -> first.automaticBackups().result() != null);
        assertEquals(1, Backups.list(first.profile().directoryPath()).size());

        // As the window does before it asks the user. Everything else still runs.
        runtime.manager().beginClosing();
        runtime.manager().updateBackups(second, new BackupSchedule(1, 3));
        // Many times longer than the time between two checks.
        Thread.sleep(200);
        // A check would have found that there is no backup yet, and would have planned the first one.
        assertEquals(Optional.empty(), second.automaticBackups().next(CLOCK));
        assertEquals(List.of(), Backups.list(second.profile().directoryPath()));
    }

    @Test
    void finishesAutomaticBackupBeforeStoppingServer() throws Exception {
        startWithBackups(new ServerRuntime.Limits(LONG, LONG, SHORT, LONG));
        Server server = add("server");
        startServer(server);
        server.process().send("ignore saves");
        runtime.manager().updateBackups(server, new BackupSchedule(1, 3));
        await(() -> log(server).contains("> save-all flush"));
        CompletableFuture<Void> closed = CompletableFuture.runAsync(runtime::close);
        await(() -> runtime.manager().closing());
        assertEquals(ServerState.RUNNING, server.process().state());
        assertFalse(closed.isDone());
        assertTrue(isReserved());

        // The fake server repeats it, which confirms the save.
        server.process().send("Saved the game");
        closed.get();
        assertEquals(1, Backups.list(server.profile().directoryPath()).size());
        List<String> log = log(server);
        assertTrue(log.indexOf("> save-on") < log.indexOf("> stop"), log::toString);
        assertFalse(isReserved());
        await(() -> timers() == 0);
    }

    /**
     * A drive that does not answer blocks the check before it has reserved the server.
     */
    @Test
    void waitsOnlyShortlyForBlockedCheck() throws Exception {
        CountDownLatch begun = new CountDownLatch(1);
        create(
                new ServerRuntime.Limits(LONG, LONG, SHORT, SHORT),
                new Clock() {

                    @Override
                    public Instant instant() {
                        begun.countDown();
                        awaitFinish();
                        return CLOCK.instant();
                    }

                    @Override
                    public ZoneId getZone() {
                        return CLOCK.getZone();
                    }

                    @Override
                    public Clock withZone(ZoneId zone) {
                        throw new UnsupportedOperationException();
                    }
                }
        );
        runtime.start();
        runtime.manager().updateBackups(add("server"), new BackupSchedule(1, 3));
        begun.await();
        CompletableFuture.runAsync(runtime::close).get(15, TimeUnit.SECONDS);
        // It still uses the data.
        assertTrue(isReserved());
    }

    /**
     * After a failure, the user can solve the problem and start again.
     */
    @Test
    void onlyOneTimerRunsAfterFailedStart() throws Exception {
        Path file = storage().configurationFile().resolveSibling("servers.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "damaged");
        create(ServerRuntime.Limits.DEFAULT);
        assertThrows(IOException.class, runtime::start);
        await(() -> timers() == 0);

        Files.delete(file);
        start(ServerRuntime.Limits.DEFAULT);
        assertEquals(1, timers());
        runtime.close();
        await(() -> timers() == 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings.json", "servers.json", "backups.json"})
    void failedStartReleasesEverything(String damaged) throws Exception {
        Path file = Files.createDirectories(DataFolder.of(directory.resolve("home"))).resolve(damaged);
        Files.writeString(file, "damaged");
        create(ServerRuntime.Limits.DEFAULT);
        assertThrows(IOException.class, runtime::start);
        assertFalse(isReserved());
        assertTrue(runtime.workers().isTerminated());
        assertThrows(IllegalStateException.class, runtime::start);
        assertEquals("damaged", Files.readString(file));

        Files.delete(file);
        start(ServerRuntime.Limits.DEFAULT);
        assertTrue(isReserved());
    }

    @Test
    void refusedStartEndsItsThreads() throws Exception {
        AppStorage other = storage();
        other.lock();
        try {
            create(ServerRuntime.Limits.DEFAULT);
            assertEquals("error.already-open", assertThrows(UserException.class, runtime::start).key());
            assertTrue(runtime.workers().isTerminated());
            assertTrue(isReserved());
        } finally {
            other.unlock();
        }
    }

    /**
     * For example, if JavaFX cannot start.
     */
    @Test
    void closesWithoutStart() throws Exception {
        create(ServerRuntime.Limits.DEFAULT);
        assertTrue(isReserved());
        runtime.close();
        runtime.close();
        assertFalse(isReserved());
    }

    private void create(ServerRuntime.Limits limits) {
        startup = Startup.reserve(storage());
        runtime = new ServerRuntime(startup, limits);
    }

    /**
     * Checks all the time whether automatic backups are due.
     */
    private void create(ServerRuntime.Limits limits, Clock clock) {
        startup = Startup.reserve(storage());
        runtime = new ServerRuntime(startup, limits, clock, Duration.ofMillis(1));
    }

    private void startWithBackups(ServerRuntime.Limits limits) throws Exception {
        create(limits, CLOCK);
        runtime.start();
    }

    private static long timers() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals("backup-schedule"))
                .count();
    }

    private void start(ServerRuntime.Limits limits) throws Exception {
        create(limits);
        runtime.start();
    }

    private <T> Future<T> work(Callable<T> work) {
        FutureTask<T> task = new FutureTask<>(work);
        runtime.workers().runHeavy(task);
        return task;
    }

    private AppStorage storage() {
        return AppStorage.inHome(directory.resolve("home"));
    }

    private Server add(String name) throws Exception {
        Path folder = Files.createDirectories(directory.resolve(name).resolve("world")).getParent();
        Files.writeString(folder.resolve("world/level.dat"), "world");
        Eula.setAccepted(folder, true);
        return runtime.manager().add(ServerProfile.create(name, FakeServer.createJar(folder)));
    }

    private void awaitFinish() {
        while (finish.getCount() > 0) {
            try {
                finish.await();
            } catch (InterruptedException e) {
                // Ignored on purpose.
            }
        }
    }

    private static void startServer(Server server) throws Exception {
        server.start();
        awaitState(server, ServerState.RUNNING);
    }

    private static List<String> log(Server server) {
        return server.process().log().readSince(0).lines();
    }

    /**
     * Whether the data is locked. {@link AppStorage} also finds a lock of the same process.
     */
    private boolean isReserved() {
        AppStorage probe = storage();
        try {
            probe.lock();
            probe.unlock();
            return false;
        } catch (UserException e) {
            return true;
        }
    }

    private static void awaitState(Server server, ServerState state) throws InterruptedException {
        await(() -> server.process().state() == state);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            Thread.sleep(20);
        }
    }
}
