package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A server, a drive, or the operating system that does not answer must hold up nothing else.
 */
@Timeout(60)
class BlockedProcessTest {

    /**
     * More than any system keeps for a process that does not read.
     */
    private static final String LARGE = "x".repeat(4 << 20);

    @TempDir
    Path directory;

    private Server server;
    private ServerProcess process;

    @BeforeEach
    void setUp() throws Exception {
        create(false, Configuration.defaults().servers());
        Eula.setAccepted(directory, true);
    }

    private void create(boolean autoRestart, ServerSettings settings) throws Exception {
        ServerProfile created = ServerProfile.create("Test", FakeServer.createJar(directory));
        server = new Server(
                new ServerProfile(
                        created.id(),
                        created.name(),
                        created.directory(),
                        created.jarName(),
                        512,
                        512,
                        "",
                        "",
                        "",
                        false,
                        false,
                        autoRestart
                ),
                settings
        );
        process = server.process();
    }

    @AfterEach
    void tearDown() throws Exception {
        quickly(() -> {
            process.kill();
            return null;
        });
        await(() -> !process.state().isActive());
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!quickly(condition::getAsBoolean)) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            Thread.sleep(20);
        }
    }

    private void awaitState(ServerState state) throws Exception {
        await(() -> process.state() == state);
    }

    /**
     * What the window does on its own thread. Fails if it has to wait for a blocked step, which only ends later.
     */
    private static <T> T quickly(Callable<T> action) throws Exception {
        try {
            return inBackground(action).get(5, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    private static <T> CompletableFuture<T> inBackground(Callable<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                result.complete(action.call());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    private CompletableFuture<Void> startInBackground() {
        return inBackground(() -> {
            server.start();
            return null;
        });
    }

    private void run(Runnable action) throws Exception {
        quickly(() -> {
            action.run();
            return null;
        });
    }

    private void send(String command) throws Exception {
        quickly(() -> {
            process.send(command);
            return null;
        });
    }

    private List<String> log() {
        return process.log().readSince(0).lines();
    }

    private long launches() {
        return log().stream().filter(line -> line.contains("Done (")).count();
    }

    private String refused(Callable<?> action) {
        return assertThrows(UserException.class, () -> quickly(action)).key();
    }

    private void assertNothingElseBegins() {
        assertEquals(
                "error.server.running",
                refused(() -> {
                    server.start();
                    return null;
                })
        );
        assertEquals("error.server.running", refused(() -> server.whileStopped(() -> null)));
        assertEquals("error.server.busy", refused(() -> WorldBackup.create(server)));
        assertFalse(process.isReserved());
    }

    @Test
    void stateIsKnownDuringLaunch() throws Exception {
        try (ProcessGate gate = ProcessGate.duringLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            assertEquals(ServerState.STARTING, quickly(process::state));
            assertEquals(List.of(), quickly(process::players));
            assertEquals(Duration.ZERO, quickly(process::uptime));
            assertEquals(Optional.empty(), quickly(process::handle));
            // Another server that starts now must notice the port.
            assertEquals(25565, quickly(process::address).orElseThrow().port());
            assertNothingElseBegins();
            // Typed before the process exists.
            send("first");
            gate.open();
            start.get();
            await(() -> log().stream().anyMatch(line -> line.endsWith("]: first")));
            assertEquals(1, launches());
        }
    }

    @Test
    void stopDuringLaunchReachesNewProcess() throws Exception {
        try (ProcessGate gate = ProcessGate.duringLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            run(process::stop);
            assertEquals(ServerState.STOPPING, quickly(process::state));
            assertNothingElseBegins();
            gate.open();
            start.get();
            awaitState(ServerState.STOPPED);
            assertTrue(log().contains("[Spawnhelm] Exit code: 0"), log()::toString);
        }
    }

    @Test
    void killDuringLaunchEndsNewProcess() throws Exception {
        try (ProcessGate gate = ProcessGate.duringLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            run(process::stop);
            run(process::kill);
            gate.open();
            start.get();
            awaitState(ServerState.STOPPED);
            assertFalse(log().contains("[Spawnhelm] Exit code: 0"), log()::toString);
        }
    }

    /**
     * The drive with the server answers only after the user has given up.
     */
    @Test
    void stopBeforeLaunchCreatesNoProcess() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            run(process::stop);
            gate.open();
            start.get();
            assertEquals(ServerState.STOPPED, process.state());
            assertEquals(Optional.empty(), process.lastStart());
        }
    }

    @Test
    void closingBeforeLaunchCreatesNoProcess() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            run(process::beginClosing);
            gate.open();
            start.get();
            assertEquals(ServerState.STOPPED, process.state());
            assertEquals(Optional.empty(), process.lastStart());
        }
    }

    @Test
    void restartBeforeLaunchStartsOnce() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            run(server::restart);
            assertEquals(ServerState.STOPPING, process.state());
            gate.open();
            start.get();
            awaitState(ServerState.RUNNING);
            assertEquals(1, launches());
            assertEquals(0, process.automaticRestarts());
        }
    }

    @Test
    void failedLaunchLeavesServerAsBefore() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 1)) {
            CompletableFuture<Void> start = startInBackground();
            gate.awaitReached();
            send("lost");
            Eula.setAccepted(directory, false);
            gate.open();
            UserException error = assertInstanceOf(
                    UserException.class,
                    assertThrows(ExecutionException.class, start::get).getCause()
            );
            assertEquals("error.eula", error.key());
            assertEquals(ServerState.STOPPED, process.state());
            assertTrue(log().contains("[Spawnhelm] Not delivered: lost"), log()::toString);
            // The next launch must not get it.
            Eula.setAccepted(directory, true);
            server.start();
            awaitState(ServerState.RUNNING);
            process.stop();
            awaitState(ServerState.STOPPED);
            assertFalse(log().stream().anyMatch(line -> line.endsWith("]: lost")), log()::toString);
        }
    }

    /**
     * An unexpected error must not leave a server that seems to start forever.
     */
    @Test
    void unexpectedErrorLeavesServerAsBefore() throws Exception {
        ProcessGate.install(
                server,
                new ProcessIO() {
                    @Override
                    Process start(ServerProfile profile, List<String> command) {
                        throw new IllegalStateException("for this test");
                    }
                }
        );
        assertThrows(IllegalStateException.class, server::start);
        assertEquals(ServerState.STOPPED, process.state());
        ProcessGate.install(server, new ProcessIO());
        server.start();
        awaitState(ServerState.RUNNING);
    }

    @Test
    void stopCancelsBlockedAutomaticRestart() throws Exception {
        create(true, Configuration.defaults().servers());
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 2)) {
            server.start();
            awaitState(ServerState.RUNNING);
            send("crash");
            gate.awaitReached();
            assertEquals(ServerState.STARTING, quickly(process::state));
            assertEquals(1, process.crashes());
            assertNothingElseBegins();
            run(process::stop);
            gate.open();
            awaitState(ServerState.STOPPED);
            assertEquals(1, launches());
            assertEquals(0, process.automaticRestarts());
        }
    }

    /**
     * The end of a backup begins the restart that has waited for it.
     */
    @Test
    void stateIsKnownDuringRestartAfterReservation() throws Exception {
        try (ProcessGate gate = ProcessGate.duringLaunch(server, 2)) {
            server.start();
            awaitState(ServerState.RUNNING);
            process.reserve(false);
            server.restart();
            awaitState(ServerState.STOPPED);
            CompletableFuture<Void> release = inBackground(() -> {
                process.release();
                return null;
            });
            gate.awaitReached();
            assertEquals(ServerState.STARTING, quickly(process::state));
            assertFalse(quickly(process::isReserved));
            assertNothingElseBegins();
            gate.open();
            release.get();
            await(() -> launches() == 2 && process.state() == ServerState.RUNNING);
        }
    }

    /**
     * With a real pipe that is full, because the server does not read it.
     */
    @Test
    void serverThatDoesNotReadCanStillBeKilled() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        send("block input");
        await(() -> log().contains("Input blocked"));
        send(LARGE);
        send("later");
        assertEquals(ServerState.RUNNING, quickly(process::state));
        run(process::stop);
        assertEquals(ServerState.STOPPING, quickly(process::state));
        run(process::kill);
        awaitState(ServerState.STOPPED);
        // The first one was already being written. The others have a reason if the thread that writes has noticed the
        // end first. Then their order can differ, because the thread that reads the output reports the rest meanwhile.
        await(() -> log().stream().filter(line -> line.startsWith("[Spawnhelm] Not delivered: ")).count() == 3);
        assertEquals(
                List.of("[Spawnhelm] Not delivered: later", "[Spawnhelm] Not delivered: stop"),
                log().stream()
                        .filter(line -> line.startsWith("[Spawnhelm] Not delivered: ") && line.length() < 100)
                        .map(line -> line.replaceFirst(" \\(.*", ""))
                        .sorted()
                        .toList()
        );
        await(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.getName().equals("server-input")));
    }

    @Test
    void fullQueueRefusesCommandsButStillStops() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeCommand(server, "hold")) {
            server.start();
            awaitState(ServerState.RUNNING);
            send("hold");
            gate.awaitReached();
            List<String> sent = new ArrayList<>();
            for (int i = 0; i < ServerInput.LIMIT; i++) {
                send("number " + i);
                sent.add("number " + i);
            }
            assertEquals(
                    "error.server.input",
                    refused(() -> {
                        process.send("too much");
                        return null;
                    })
            );
            assertFalse(log().contains("> too much"));
            // A backup needs the queue too.
            assertThrows(UserException.class, () -> quickly(() -> WorldBackup.create(server)));
            assertFalse(process.isReserved());
            run(process::stop);
            gate.open();
            awaitState(ServerState.STOPPED);
            assertEquals(
                    sent,
                    log().stream()
                            .filter(line -> line.contains("]: number "))
                            .map(line -> line.substring(line.indexOf("number ")))
                            .toList()
            );
        }
    }

    @Test
    void commandsOfOldProcessNeverReachNewOne() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeCommand(server, "hold")) {
            server.start();
            awaitState(ServerState.RUNNING);
            ProcessHandle old = process.handle().orElseThrow();
            send("hold");
            gate.awaitReached();
            send("stale");
            run(server::restart);
            // The user ends the process outside this application.
            old.destroyForcibly();
            await(() -> launches() == 2 && process.state() == ServerState.RUNNING);
            assertTrue(log().contains("[Spawnhelm] Not delivered: stale"), log()::toString);
            send("fresh");
            await(() -> log().stream().anyMatch(line -> line.endsWith("]: fresh")));
            gate.open();
            await(() -> log().stream().anyMatch(line -> line.startsWith("[Spawnhelm] Not delivered: hold")));
            run(process::stop);
            awaitState(ServerState.STOPPED);
            assertFalse(
                    log().stream().anyMatch(line -> line.endsWith("]: stale") || line.endsWith("]: hold")),
                    log()::toString
            );
        }
    }

    @Test
    void failedCommandIsReportedAndLaterOnesKeepTheirOrder() throws Exception {
        ProcessGate.install(
                server,
                new ProcessIO() {
                    @Override
                    void write(Process target, String line) throws IOException {
                        if (line.equals("bad")) {
                            throw new IOException("Broken pipe");
                        }
                        super.write(target, line);
                    }
                }
        );
        server.start();
        awaitState(ServerState.RUNNING);
        for (String command : List.of("before", "bad", "after")) {
            send(command);
        }
        process.stop();
        awaitState(ServerState.STOPPED);
        assertTrue(log().contains("[Spawnhelm] Not delivered: bad (Broken pipe)"), log()::toString);
        assertEquals(
                List.of("before", "after"),
                log().stream()
                        .filter(line -> line.endsWith("]: before") || line.endsWith("]: after"))
                        .map(line -> line.substring(line.lastIndexOf(' ') + 1))
                        .toList()
        );
    }

    @Test
    void refusesCommandsWithoutProcess() throws Exception {
        assertEquals("error.server.stopped", assertThrows(UserException.class, () -> process.send("list")).key());
        assertEquals(List.of(), log());
        // Nothing was typed.
        process.send(" ");
    }

    /**
     * An answer to an earlier command says nothing about the world while the request for this backup still waits.
     */
    @Test
    void earlierConfirmationDoesNotCount() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), "world");
        try (ProcessGate gate = ProcessGate.beforeCommand(server, "save-off")) {
            server.start();
            awaitState(ServerState.RUNNING);
            send("save later");
            CompletableFuture<Path> backup = inBackground(() -> WorldBackup.create(server));
            gate.awaitReached();
            await(() -> log().stream().anyMatch(line -> line.endsWith("]: Saved the game")));
            // A new line shows that the previous one was handled, and that the backup still waits.
            await(() -> log().stream().anyMatch(line -> line.endsWith("]: Saving has ended")));
            assertFalse(log().contains("> save-on"));
            assertFalse(Files.exists(directory.resolve("backups")));
            gate.open();
            assertTrue(Files.exists(backup.get()));
        }
    }

    @Test
    void savingGoesOnAfterBackupOfBlockedServer() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), "world");
        Configuration.Loaded loaded = Configuration.load(
                Files.writeString(directory.resolve("spawnhelm.properties"), "backup.save-timeout-seconds=1"));
        create(false, loaded.configuration().servers());
        try (ProcessGate gate = ProcessGate.beforeCommand(server, "hold")) {
            server.start();
            awaitState(ServerState.RUNNING);
            send("hold");
            gate.awaitReached();
            CompletableFuture<Path> backup = inBackground(() -> WorldBackup.create(server));
            await(process::isReserved);
            UserException error = assertInstanceOf(
                    UserException.class,
                    assertThrows(ExecutionException.class, backup::get).getCause()
            );
            assertEquals("error.backup.save", error.key());
            assertFalse(process.isReserved());
            gate.open();
            // The fake server confirms by repeating the command.
            await(() -> log().stream().anyMatch(line -> line.endsWith("]: save-on")));
            List<String> answers = log().stream().filter(line -> line.contains("]: save-o")).toList();
            assertTrue(answers.getFirst().endsWith("save-off") && answers.getLast().endsWith("save-on"));
        }
    }
}
