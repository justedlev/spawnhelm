package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.Backups;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class ServerProcessTest {

    @TempDir
    Path directory;

    private Server server;

    @BeforeEach
    void setUp() throws Exception {
        server = new Server(profile(false), Configuration.defaults().servers());
        Eula.setAccepted(directory, true);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.process().kill();
        await(() -> !server.process().state().isActive());
    }

    private ServerProfile profile(boolean autoRestart) throws Exception {
        ServerProfile created = ProfileFactory.create("Test", FakeServer.createJar(directory));
        return new ServerProfile(
                created.id(), created.name(), created.directory(), created.jarName(),
                512, 512, "", "", "", false, false, autoRestart
        );
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            Thread.sleep(20);
        }
    }

    private void awaitState(ServerState state) throws InterruptedException {
        await(() -> server.process().state() == state);
    }

    private List<String> log() {
        return server.process().log().readSince(0).lines();
    }

    private long launches() {
        return log().stream().filter(line -> line.contains("Done (")).count();
    }

    @Test
    void startsTracksPlayersAndStops() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        assertTrue(log().contains("[12:00:00] [main/INFO]: Starting минкрафт"));

        server.process().send("Steve joined the game");
        server.process().send("Alex joined the game");
        server.process().send("Steve left the game");
        await(() -> server.process().players().equals(List.of("Alex")));

        assertThrows(UserException.class, server::start);
        server.process().stop();
        awaitState(ServerState.STOPPED);
        assertTrue(server.process().players().isEmpty());
    }

    @Test
    void measuresRunningServerOnly() throws Exception {
        UsageHistory history = server.usage();
        try (UsageMonitor monitor = new UsageMonitor(Duration.ofMillis(300), () -> List.of(server))) {
            server.start();
            await(() -> history.latest().cpu().isPresent());
            ResourceUsage usage = history.latest();
            assertTrue(usage.cpu().getAsDouble() >= 0 && usage.cpu().getAsDouble() <= 1);
            // A Java process needs at least some megabytes, and the whole computer has less than a petabyte.
            assertTrue(usage.memory().orElseThrow() > 5L << 20 && usage.memory().orElseThrow() < 1L << 50);
            server.process().send("Steve joined the game");
            await(() -> history.points().getLast().players().equals(OptionalInt.of(1)));

            server.process().kill();
            await(() -> !server.process().state().isActive());
            await(() -> history.latest().equals(ResourceUsage.UNKNOWN));
            assertTrue(history.highestMemory().isPresent());
            assertTrue(history.points().size() > 1);
        }
    }

    @Test
    void refusesToStartWithoutEulaOrJar() throws Exception {
        Eula.setAccepted(directory, false);
        assertEquals("error.eula", assertThrows(UserException.class, server::start).key());
        Files.delete(server.profile().jarPath());
        assertEquals("error.jar.missing", assertThrows(UserException.class, server::start).key());
        assertEquals(ServerState.STOPPED, server.process().state());
    }

    /**
     * The first process must be the server itself, not a script that would survive its end.
     */
    @Test
    void startsAndKillsForgeWithoutItsScript() throws Exception {
        String version = "libraries/net/neoforged/neoforge/21.1.268";
        Files.createDirectories(directory.resolve(version));
        for (String file : List.of("unix_args.txt", "win_args.txt")) {
            Files.writeString(
                    directory.resolve(version).resolve(file),
                    "-classpath\n\"my server.jar\"\n" + FakeServer.class.getName() + "\n"
            );
        }
        Files.writeString(directory.resolve("run.sh"), "java @" + version + "/unix_args.txt \"$@\"\n");
        ServerProfile created = ProfileFactory.create("Forge", directory.resolve("run.sh"));
        server = new Server(
                new ServerProfile(
                        created.id(), created.name(), created.directory(), created.jarName(),
                        512, 512, "", "", "", false, false, false
                ), Configuration.defaults().servers()
        );
        server.start();
        awaitState(ServerState.RUNNING);
        assertEquals(
                1, ProcessHandle.current().children()
                        .filter(child -> child.info().command().orElse("").contains("java"))
                        .count()
        );
        server.process().kill();
        awaitState(ServerState.STOPPED);
    }

    @Test
    void restarts() throws Exception {
        assertEquals(Optional.empty(), server.process().lastStart());
        server.start();
        awaitState(ServerState.RUNNING);
        Instant first = server.process().lastStart().orElseThrow();
        server.restart();
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
        Instant second = server.process().lastStart().orElseThrow();
        assertTrue(second.isAfter(first));
        server.process().kill();
        awaitState(ServerState.STOPPED);
        assertEquals(second, server.process().lastStart().orElseThrow());
        assertEquals(0, server.process().crashes());
        assertEquals(0, server.process().automaticRestarts());
    }

    @Test
    void stopCancelsRestart() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        synchronized (server.process()) {
            server.restart();
            server.process().stop();
        }
        awaitState(ServerState.STOPPED);
        assertEquals(1, launches());
    }

    @Test
    void reportsCrash() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("crash");
        awaitState(ServerState.CRASHED);
        assertEquals(1, launches());
    }

    @Test
    void limitsAutomaticRestarts() throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        for (int launch = 1; launch <= Configuration.defaults().servers().automaticRestarts() + 1; launch++) {
            int expected = launch;
            await(() -> launches() == expected && server.process().state() == ServerState.RUNNING);
            server.process().send("crash");
        }
        awaitState(ServerState.CRASHED);
        assertEquals(Configuration.defaults().servers().automaticRestarts() + 1, launches());
        assertEquals(launches(), server.process().crashes());
        assertEquals(Configuration.defaults().servers().automaticRestarts(), server.process().automaticRestarts());

        // A start by the user allows new restarts, but does not forget the earlier ones.
        server.start();
        awaitState(ServerState.RUNNING);
        assertEquals(launches() - 1, server.process().crashes());
        assertEquals(Configuration.defaults().servers().automaticRestarts(), server.process().automaticRestarts());
    }

    @Test
    void usesConfiguredLimits() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), "world");
        server = new Server(profile(true), settings("backup.save-timeout-seconds=1\nserver.automatic-restarts=0"));
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("ignore saves");
        assertEquals(
                "error.backup.save",
                assertThrows(UserException.class, () -> WorldBackup.create(server)).key()
        );
        server.process().send("crash");
        awaitState(ServerState.CRASHED);
        assertEquals(1, launches());
    }

    private ServerSettings settings(String content) throws Exception {
        Configuration.Loaded loaded = Configuration.load(
                Files.writeString(directory.resolve("spawnkeeper.properties"), content));
        assertEquals(List.of(), loaded.problems());
        return loaded.configuration().servers();
    }

    @Test
    void cannotStartWhileWorldIsReserved() throws Exception {
        server.process().reserve(true);
        assertEquals("error.server.busy", assertThrows(UserException.class, server::start).key());
        server.process().release();
        server.start();
        assertEquals(
                "error.backup.running",
                assertThrows(UserException.class, () -> server.process().reserve(true)).key()
        );
    }

    @Test
    void backsUpRunningServerAndRestoresOnlyWhenStopped() throws Exception {
        Path level = Files.writeString(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), "old");
        server.start();
        awaitState(ServerState.RUNNING);
        Path backup = WorldBackup.create(server);
        assertTrue(log().indexOf("> save-off") < log().indexOf("> save-all flush"));
        assertTrue(log().contains("> save-on"));
        assertThrows(UserException.class, () -> WorldBackup.restore(server, backup));
        assertThrows(UserException.class, () -> WorldBackup.restoreAndDeleteCurrent(server, backup));
        assertEquals("old", Files.readString(level));

        server.process().stop();
        awaitState(ServerState.STOPPED);
        Files.writeString(level, "new");
        WorldBackup.restore(server, backup);
        assertEquals("old", Files.readString(level));
        assertEquals(
                Set.of(Backups.Kind.ARCHIVE, Backups.Kind.REPLACED_WORLD),
                Backups.list(directory).stream().map(Backups.Backup::kind).collect(Collectors.toSet())
        );
    }

    @Test
    void refusesToBackUpRunningFoliaServerBeforeSendingCommands() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), "world");
        FakeServer.createFoliaJar(directory);
        assertFalse(server.allowsBackupWhileRunning());
        assertTrue(Files.exists(WorldBackup.create(server)));

        // The state cannot change while this thread holds the lock of the process.
        synchronized (server.process()) {
            server.start();
            assertFoliaBackupFails();
        }
        awaitState(ServerState.RUNNING);
        assertFoliaBackupFails();
        assertFalse(server.allowsBackupWhileRunning());
        assertEquals(List.of(), log().stream().filter(line -> line.startsWith("> ")).toList());
        assertEquals(1, Backups.list(directory).size());

        synchronized (server.process()) {
            server.process().stop();
            assertEquals(
                    "error.backup.busy",
                    assertThrows(UserException.class, () -> WorldBackup.create(server)).key()
            );
        }
        awaitState(ServerState.STOPPED);
        // The same folder can get another type of server.
        FakeServer.createJar(directory);
        assertTrue(server.allowsBackupWhileRunning());
        server.start();
        await(() -> launches() == 2);
        awaitState(ServerState.RUNNING);
        WorldBackup.create(server);
        assertTrue(log().contains("> save-on"));
    }

    private void assertFoliaBackupFails() {
        assertEquals(
                "error.backup.folia",
                assertThrows(UserException.class, () -> WorldBackup.create(server)).key()
        );
        assertFalse(server.isBusy());
    }

    @Test
    void deletesBackupsOfRunningServerButNotDuringOtherWork() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), "world");
        Path backup = WorldBackup.create(server);
        server.process().reserve(false);
        assertEquals(
                "error.server.busy",
                assertThrows(UserException.class, () -> WorldBackup.delete(server, backup)).key()
        );
        assertTrue(Files.exists(backup));
        assertTrue(server.isBusy());
        server.process().release();

        server.start();
        awaitState(ServerState.RUNNING);
        WorldBackup.delete(server, backup);
        assertFalse(Files.exists(backup));
        assertFalse(server.isBusy());

        assertThrows(UserException.class, () -> WorldBackup.delete(server, directory.resolve("world")));
        assertFalse(server.isBusy());
    }

    @Test
    void automaticRestartWaitsForReservedWorld() throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().reserve(false);
        server.process().send("crash");
        awaitState(ServerState.CRASHED);
        assertEquals(1, launches());

        server.process().release();
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
    }

    @Test
    void requestedRestartWaitsForReservedWorldAndCanBeCanceled() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().reserve(false);
        server.restart();
        awaitState(ServerState.STOPPED);
        server.process().stop();
        server.process().release();
        assertEquals(ServerState.STOPPED, server.process().state());
        assertEquals(1, launches());
    }

    @Test
    void refusesNewWorkUntilAllowedAgain() throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().refuseWork(true);
        assertFalse(server.process().reserveRunning());
        assertEquals(
                "error.closing", assertThrows(UserException.class, () -> server.process().reserve(false)).key()
        );
        server.restart();
        assertEquals(ServerState.RUNNING, server.process().state());
        server.process().send("crash");
        awaitState(ServerState.CRASHED);
        assertEquals("error.closing", assertThrows(UserException.class, server::start).key());

        server.process().refuseWork(false);
        // The restart was given up and not only delayed.
        assertEquals(1, launches());
        server.start();
        awaitState(ServerState.RUNNING);
    }

    @Test
    void refusingWorkGivesUpWaitingRestart() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().reserve(false);
        server.restart();
        awaitState(ServerState.STOPPED);
        server.process().refuseWork(true);
        // The work that has already begun can still end.
        assertTrue(server.isBusy());
        server.process().release();
        assertFalse(server.isBusy());
        assertEquals(ServerState.STOPPED, server.process().state());
        assertEquals(1, launches());
    }

    @Test
    void discardsBackupWhenServerStopsMeanwhile() throws Exception {
        byte[] content = new byte[48 * 1024 * 1024];
        new Random(1).nextBytes(content);
        Files.write(Files.createDirectory(directory.resolve("world")).resolve("level.dat"), content);
        server.start();
        awaitState(ServerState.RUNNING);
        var backup = CompletableFuture.supplyAsync(() -> assertThrows(
                UserException.class,
                () -> WorldBackup.create(server)
        ));
        await(() -> {
            String[] files = directory.resolve("backups").toFile().list();
            return files != null && files.length > 0;
        });
        server.process().stop();
        assertEquals("error.backup.interrupted", backup.get().key());
        assertEquals(List.of(), Backups.list(directory));
        assertFalse(server.isBusy());
    }

    /**
     * The window calls these methods, so they must return although nothing reads the input of the server. The output is
     * still read, or the server could block as well and never read its input again.
     */
    @Test
    void blockedWriteBlocksNothingElse() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("only write");
        server.process().send(FakeServer.LARGE_COMMAND);
        await(() -> log().stream().anyMatch(LogEvents::isSaved));
        long position = server.process().log().position();
        await(() -> server.process().log().position() > position + 100);
        assertEquals(ServerState.RUNNING, server.process().state());
        server.process().send("list");
        // The server confirms a save all the time, but has not read this command.
        assertFalse(server.process().save(Duration.ofMillis(200)));
        server.process().stop();
        assertEquals(ServerState.STOPPING, server.process().state());
        server.process().kill();
        awaitState(ServerState.STOPPED);
        awaitInputThreadsEnd();
    }

    @Test
    void writesCommandsInOrder() throws Exception {
        Path end = directory.resolve("end");
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("pause " + end);
        await(() -> log().contains("Paused"));
        server.process().send(FakeServer.LARGE_COMMAND);
        List<String> commands = IntStream.range(0, 50).mapToObj(i -> "say " + i).toList();
        commands.forEach(server.process()::send);
        server.process().stop();
        // Too late, because the server ends before it reads this.
        server.process().send("say late");
        assertFalse(log().stream().anyMatch(line -> line.endsWith("INFO]: say 0")));

        Files.createFile(end);
        awaitState(ServerState.STOPPED);
        List<String> lines = log();
        assertTrue(lines.contains("Large command: " + FakeServer.LARGE_COMMAND.length()));
        assertEquals(
                commands, lines.stream()
                        .filter(line -> line.contains("INFO]: say "))
                        .map(line -> line.substring(line.indexOf("say ")))
                        .toList()
        );
        List<String> expected = new ArrayList<>(commands);
        expected.add("stop");
        expected.add("say late");
        assertEquals(
                expected, lines.stream()
                        .filter(line -> line.startsWith("> say") || line.equals("> stop"))
                        .map(line -> line.substring(2))
                        .toList()
        );
        assertTrue(lines.contains("[Spawnkeeper] Exit code: 0"));
    }

    @Test
    void commandsNeverReachNextProcess() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("ignore input");
        await(() -> log().contains("Ignoring input"));
        server.process().send(FakeServer.LARGE_COMMAND);
        server.process().send("say old");
        server.process().kill();
        awaitState(ServerState.STOPPED);
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("say new");
        await(() -> log().stream().anyMatch(line -> line.endsWith("INFO]: say new")));
        assertFalse(log().stream().anyMatch(line -> line.endsWith("INFO]: say old")));
    }

    @Test
    void reportsFailedWriteAndGoesOn() throws Exception {
        AtomicBoolean broken = new AtomicBoolean(true);
        server.process().setLauncher(builder -> {
            Process process = builder.start();
            OutputStream output = new FilterOutputStream(process.getOutputStream()) {
                @Override
                public void write(byte[] bytes) throws IOException {
                    if (broken.get()) {
                        throw new IOException("Broken for the test");
                    }
                    out.write(bytes);
                }
            };
            return new ChangedProcess(process, process.getInputStream(), output);
        });
        server.start();
        awaitState(ServerState.RUNNING);
        assertFalse(server.process().save(Duration.ofMillis(200)));
        await(() -> log().contains("[Spawnkeeper] Broken for the test"));
        assertEquals(ServerState.RUNNING, server.process().state());
        broken.set(false);
        assertTrue(server.process().save(Duration.ofSeconds(20)));
        server.process().stop();
        awaitState(ServerState.STOPPED);
    }

    @Test
    void startsOnlyOneProcess() throws Exception {
        AtomicInteger processes = new AtomicInteger();
        server.process().setLauncher(builder -> {
            processes.incrementAndGet();
            return builder.start();
        });
        CountDownLatch begin = new CountDownLatch(1);
        List<CompletableFuture<String>> starts = Stream.generate(() -> CompletableFuture.supplyAsync(() -> {
            try {
                begin.await();
                server.start();
                return "started";
            } catch (UserException e) {
                return e.key();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, task -> new Thread(task).start())).limit(8).toList();
        begin.countDown();
        List<String> results = new ArrayList<>();
        for (CompletableFuture<String> start : starts) {
            results.add(start.get());
        }
        assertEquals(1, results.stream().filter("started"::equals).count());
        assertEquals(7, results.stream().filter("error.server.running"::equals).count());
        assertEquals(1, processes.get());
    }

    @Test
    void launchInProgressCountsAsActive() throws Exception {
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var start = startInBackground();
            launch.awaitReached();
            assertEquals(ServerState.STARTING, server.process().state());
            assertEquals(Duration.ZERO, server.process().uptime());
            assertEquals(Optional.empty(), server.process().lastStart());
            // Another server that is about to start must find it.
            assertEquals(Optional.of(ServerAddress.of(directory)), server.process().address());
            assertEquals("error.server.running", assertThrows(UserException.class, server::start).key());
            assertEquals(
                    "error.server.running",
                    assertThrows(UserException.class, () -> server.whileStopped(() -> null)).key()
            );
            assertEquals(
                    "error.backup.running",
                    assertThrows(UserException.class, () -> server.process().reserve(true)).key()
            );
            assertEquals(
                    "error.backup.busy", assertThrows(UserException.class, () -> WorldBackup.create(server)).key()
            );
            assertFalse(server.process().reserveRunning());
            assertFalse(server.isBusy());
            server.process().send("say early");
            launch.close();
            start.get();
        }
        await(() -> log().stream().anyMatch(line -> line.endsWith("INFO]: say early")));
        assertEquals(ServerState.RUNNING, server.process().state());
    }

    @Test
    void stopDuringLaunchIsDelivered() throws Exception {
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var start = startInBackground();
            launch.awaitReached();
            server.process().stop();
            assertEquals(ServerState.STOPPING, server.process().state());
            launch.close();
            start.get();
        }
        awaitState(ServerState.STOPPED);
        assertTrue(log().contains("[Spawnkeeper] Exit code: 0"));
        assertEquals(1, launches());
    }

    @Test
    void killDuringLaunchEndsNewProcess() throws Exception {
        AtomicReference<Process> process = new AtomicReference<>();
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        server.process().setLauncher(builder -> {
            process.set(builder.start());
            reached.countDown();
            await(finish);
            return process.get();
        });
        var start = startInBackground();
        reached.await();
        server.process().kill();
        // Another start could otherwise create a second process.
        assertEquals("error.server.running", assertThrows(UserException.class, server::start).key());
        finish.countDown();
        start.get();
        awaitState(ServerState.STOPPED);
        assertFalse(process.get().isAlive());
        assertEquals(0, server.process().crashes());
    }

    @Test
    void restartDuringLaunchLaunchesAgain() throws Exception {
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var start = startInBackground();
            launch.awaitReached();
            server.restart();
            launch.close();
            start.get();
        }
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
    }

    /**
     * The process is not created anymore if the server was asked to stop before. A launch that was faster than this
     * thread is ended and tried again.
     */
    @ParameterizedTest
    @ValueSource(strings = {"stop", "kill", "restart"})
    void cancelsLaunchBeforeProcessExists(String action) throws Exception {
        AtomicInteger processes = new AtomicInteger();
        server.process().setLauncher(builder -> {
            processes.incrementAndGet();
            return builder.start();
        });
        while (!log().contains("[Spawnkeeper] Start canceled")) {
            server.process().kill();
            awaitState(ServerState.STOPPED);
            processes.set(0);
            var start = startInBackground();
            while (server.process().state() == ServerState.STOPPED && !start.isDone()) {
                Thread.onSpinWait();
            }
            switch (action) {
                case "stop" -> server.process().stop();
                case "kill" -> server.process().kill();
                default -> server.restart();
            }
            start.get();
        }
        if (action.equals("restart")) {
            awaitState(ServerState.RUNNING);
            assertEquals(1, processes.get());
        } else {
            assertEquals(ServerState.STOPPED, server.process().state());
            assertEquals(0, processes.get());
        }
    }

    @Test
    void restartDuringStopStartsAgain() throws Exception {
        Path end = directory.resolve("end");
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("pause " + end);
        await(() -> log().contains("Paused"));
        server.process().stop();
        server.restart();
        server.restart();
        Files.createFile(end);
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
        assertEquals(1, log().stream().filter("> stop"::equals).count());
    }

    @Test
    void failedLaunchLeavesServerUsable() throws Exception {
        server.process().setLauncher(builder -> {
            throw new IOException("No process for the test");
        });
        assertEquals("No process for the test", assertThrows(IOException.class, server::start).getMessage());
        assertEquals(ServerState.STOPPED, server.process().state());
        server.process().setLauncher(builder -> {
            throw new IllegalStateException("Unexpected");
        });
        assertThrows(IllegalStateException.class, server::start);
        assertEquals(ServerState.STOPPED, server.process().state());
        assertEquals("done", server.whileStopped(() -> "done"));

        server.process().setLauncher(ProcessBuilder::start);
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().setLauncher(builder -> {
            throw new IllegalStateException("Unexpected");
        });
        server.restart();
        awaitState(ServerState.CRASHED);
        assertTrue(log().contains("[Spawnkeeper] Restart failed: Unexpected"));
        assertEquals(0, server.process().crashes());
    }

    @Test
    void failedLaunchGivesUpRequestedRestart() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        server.process().setLauncher(builder -> {
            reached.countDown();
            await(finish);
            throw new IOException("No process for the test");
        });
        var start = startInBackground();
        reached.await();
        server.restart();
        finish.countDown();
        assertThrows(ExecutionException.class, start::get);
        assertEquals(ServerState.STOPPED, server.process().state());
        server.process().reserve(true);
        server.process().release();
        assertEquals(ServerState.STOPPED, server.process().state());
    }

    /**
     * A backup of a server that is just starting is refused, but it can reserve the server for a moment.
     */
    @Test
    void restartAfterCanceledLaunchWaitsForReservation() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        server.process().setLauncher(builder -> {
            reached.countDown();
            await(finish);
            return builder.start();
        });
        var start = startInBackground();
        reached.await();
        server.process().reserve(false);
        server.restart();
        finish.countDown();
        start.get();
        awaitState(ServerState.STOPPED);
        assertEquals(1, launches());
        server.process().release();
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
    }

    @Test
    void countsRestartsFromBeginningAfterStableTime() throws Exception {
        ServerSettings defaults = Configuration.defaults().servers();
        // Every uptime is longer than this.
        server = new Server(
                profile(true),
                new ServerSettings(defaults.saveTimeout(), 1, Duration.ZERO, defaults.consoleLines())
        );
        server.start();
        for (int launch = 1; launch <= 3; launch++) {
            int expected = launch;
            await(() -> launches() == expected && server.process().state() == ServerState.RUNNING);
            server.process().send("crash");
        }
        await(() -> launches() == 4 && server.process().state() == ServerState.RUNNING);
        assertEquals(3, server.process().crashes());
        assertEquals(3, server.process().automaticRestarts());
    }

    @ParameterizedTest
    @ValueSource(strings = {"end", "stop", "kill"})
    void restartsAutomaticallyOnlyAfterCrash(String action) throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        awaitState(ServerState.RUNNING);
        switch (action) {
            // The server ends itself with the exit code 0.
            case "end" -> server.process().send("stop");
            case "stop" -> {
                server.process().send("ignore stop");
                server.process().stop();
                // An error while stopping is not a crash.
                server.process().send("crash");
            }
            default -> server.process().kill();
        }
        // It would be STARTING at once if a restart followed.
        await(() -> server.process().state() != ServerState.RUNNING
                && server.process().state() != ServerState.STOPPING);
        assertEquals(ServerState.STOPPED, server.process().state());
        assertEquals(action.equals("stop"), log().contains("[Spawnkeeper] Exit code: 3"));
        assertEquals(1, launches());
        assertEquals(0, server.process().crashes());
        assertEquals(0, server.process().automaticRestarts());
    }

    @Test
    void doesNotRestartWithOldJava() throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("java.lang.UnsupportedClassVersionError");
        server.process().send("crash");
        await(() -> server.process().crashes() == 1);
        assertEquals(ServerState.CRASHED, server.process().state());
        assertTrue(server.process().needsNewerJava());
        Instant first = server.process().lastStart().orElseThrow();

        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var start = startInBackground();
            launch.awaitReached();
            // Both are still about the last process, because there is no new one yet.
            assertTrue(server.process().needsNewerJava());
            assertEquals(Optional.of(first), server.process().lastStart());
            assertEquals(Duration.ZERO, server.process().uptime());
            launch.close();
            start.get();
        }
        assertFalse(server.process().needsNewerJava());
        assertTrue(server.process().lastStart().orElseThrow().isAfter(first));
        awaitState(ServerState.RUNNING);
    }

    @Test
    void restartAfterKillUsesNewProfile() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        ServerProfile old = server.profile();
        synchronized (server.process()) {
            server.process().kill();
            server.process().restart(new ServerProfile(
                    old.id(), old.name(), old.directory(), old.jarName(),
                    512, 600, "", "", "", false, false, false
            ));
        }
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
        assertEquals(1, log().stream().filter(line -> line.contains("-Xmx600M")).count());
    }

    @Test
    void failedLaunchReturnsToCrashedState() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().send("crash");
        awaitState(ServerState.CRASHED);
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var start = startInBackground();
            launch.awaitReached();
            server.process().stop();
            launch.fail();
            assertThrows(ExecutionException.class, start::get);
        }
        assertEquals(ServerState.CRASHED, server.process().state());
        server.process().setLauncher(ProcessBuilder::start);
        server.start();
        awaitState(ServerState.RUNNING);
        assertEquals(1, server.process().crashes());
    }

    @Test
    void saveEndsWithItsProcess() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
        var save = saveInBackground();
        server.process().send("crash");
        assertFalse(save.get(15, TimeUnit.SECONDS));
        assertEquals(ServerState.CRASHED, server.process().state());
    }

    /**
     * The end of the process and the beginning of the restart are one step, so the save never sees a stopped server.
     */
    @Test
    void saveEndsWithItsProcessBeforeRestart() throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        awaitState(ServerState.RUNNING);
        var save = saveInBackground();
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            server.process().send("crash");
            launch.awaitReached();
            assertFalse(save.get(15, TimeUnit.SECONDS));
            assertEquals(ServerState.STARTING, server.process().state());
        }
    }

    @Test
    void nextProcessDoesNotConfirmEarlierSave() throws Exception {
        server = new Server(profile(true), Configuration.defaults().servers());
        server.start();
        awaitState(ServerState.RUNNING);
        var save = saveInBackground();
        server.process().send("crash");
        await(() -> launches() == 2 && server.process().state() == ServerState.RUNNING);
        server.process().send("save-all flush");
        await(() -> log().stream().anyMatch(LogEvents::isSaved));
        assertFalse(save.get(15, TimeUnit.SECONDS));
        assertTrue(server.process().save(Duration.ofSeconds(20)));
    }

    /**
     * Begins a save that the server does not confirm.
     */
    private CompletableFuture<Boolean> saveInBackground() throws InterruptedException {
        server.process().send("ignore saves");
        var save = CompletableFuture.supplyAsync(() -> {
            try {
                return server.process().save(Duration.ofMinutes(1));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, task -> new Thread(task).start());
        await(() -> log().contains("> save-all flush"));
        return save;
    }

    /**
     * The output of a process can be read later than its end. Until then, there is no next process that it could change.
     */
    @Test
    void lateOutputNeverReachesNextProcess() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        AtomicReference<Process> process = new AtomicReference<>();
        InputStream late = new ByteArrayInputStream("""
                [12:00:03] [Server thread/INFO]: Steve joined the game
                java.lang.UnsupportedClassVersionError
                """.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public synchronized int read(byte[] bytes, int offset, int length) {
                await(finish);
                return super.read(bytes, offset, length);
            }
        };
        server.process().setLauncher(builder -> {
            process.set(builder.start());
            return new ChangedProcess(
                    process.get(), new SequenceInputStream(process.get().getInputStream(), late),
                    process.get().getOutputStream()
            );
        });
        server.start();
        awaitState(ServerState.RUNNING);
        server.process().kill();
        process.get().waitFor();
        assertEquals(ServerState.STOPPING, server.process().state());
        assertEquals("error.server.running", assertThrows(UserException.class, server::start).key());

        server.process().setLauncher(ProcessBuilder::start);
        finish.countDown();
        awaitState(ServerState.STOPPED);
        assertTrue(server.process().needsNewerJava());
        assertEquals(List.of(), server.process().players());
        server.start();
        awaitState(ServerState.RUNNING);
        assertFalse(server.process().needsNewerJava());
        assertEquals(List.of(), server.process().players());
    }

    private CompletableFuture<Void> startInBackground() {
        return CompletableFuture.runAsync(() -> {
            try {
                server.start();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, task -> new Thread(task).start());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitInputThreadsEnd() throws InterruptedException {
        await(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.getName().equals("server-input")));
    }

    /**
     * A process with other streams.
     */
    @RequiredArgsConstructor
    private static final class ChangedProcess extends Process {

        private final Process process;
        private final InputStream input;
        private final OutputStream output;

        @Override
        public OutputStream getOutputStream() {
            return output;
        }

        @Override
        public InputStream getInputStream() {
            return input;
        }

        @Override
        public InputStream getErrorStream() {
            return process.getErrorStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            return process.waitFor();
        }

        @Override
        public int exitValue() {
            return process.exitValue();
        }

        @Override
        public void destroy() {
            process.destroy();
        }

        @Override
        public ProcessHandle toHandle() {
            return process.toHandle();
        }
    }
}
