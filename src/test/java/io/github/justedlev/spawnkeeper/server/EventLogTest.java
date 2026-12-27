package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.files.LogFile;
import io.github.justedlev.spawnkeeper.model.BackupSchedule;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The main events of a server are in the log file, and nothing private is.
 */
@Timeout(60)
class EventLogTest {

    private static final String ID = "3f2a9c1e";

    @TempDir
    Path home;

    private Path folder;
    private LogFile log;
    private ServerManager manager;
    private Server server;

    @BeforeEach
    void setUp() throws Exception {
        log = LogFile.start(home.resolve("log"), "logging.level=DEBUG");
        folder = Files.createDirectory(home.resolve("Folder of Anna"));
        manager = new ServerManager(AppStorage.inHome(home), Configuration.defaults().servers());
        ServerProfile created = ProfileFactory.create("Server of Anna", FakeServer.createJar(folder));
        server = manager.add(new ServerProfile(
                ID + "-0000-4000-8000-000000000000", created.name(),
                created.directory(), created.jarName(), 512, 512, "", "-Dtoken=hunter2", "", false, false, true
        ));
        Eula.setAccepted(folder, true);
        Files.writeString(folder.resolve("server.properties"), "rcon.password=hunter2\nserver-ip=\n");
        Files.writeString(Files.createDirectory(folder.resolve("world")).resolve("level.dat"), "world");
    }

    @AfterEach
    void tearDown() throws Exception {
        server.process().kill();
        await(() -> !server.process().state().isActive());
        String text = log.read();
        log.close();
        for (String secret : List.of("Anna", "hunter2", "Steve", "192.0.2.7", home.toString())) {
            assertFalse(text.contains(secret), text);
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Timed out");
            Thread.sleep(20);
        }
    }

    private void awaitRunning() throws InterruptedException {
        await(() -> server.process().state() == ServerState.RUNNING);
    }

    private void assertLogged(String level, String type, String message) throws IOException {
        assertLogged(ID, level, type, message);
    }

    private void assertLogged(String id, String level, String type, String message) throws IOException {
        String text = log.read();
        assertTrue(
                text.lines().anyMatch(line -> line.contains(" " + level + " ") && line.contains("." + type + " ")
                        && line.contains(" : Server " + id + ": " + message)), () -> message + "\n" + text
        );
    }

    @Test
    void logsLifeOfServer() throws Exception {
        assertLogged("INFO", "ServerManager", "added to the list");
        server.start();
        awaitRunning();
        assertLogged("INFO", "ServerProcess", "started, process ");
        assertLogged("INFO", "ServerProcess", "ready");
        server.process().send("Steve[/192.0.2.7:50000] logged in");
        server.process().send("Steve joined the game");
        await(() -> server.process().players().equals(List.of("Steve")));

        server.process().send("crash");
        await(() -> server.process().automaticRestarts() == 1);
        awaitRunning();
        assertLogged("WARN", "ServerProcess", "crashed, exit code 3");
        assertLogged("INFO", "ServerProcess", "automatic restart 1 of 3");

        server.restart();
        assertLogged("INFO", "ServerProcess", "stopping for a restart");
        await(() -> server.process().state() != ServerState.STOPPING);
        awaitRunning();
        server.process().stop();
        await(() -> !server.process().state().isActive());
        assertLogged("INFO", "ServerProcess", "stopping");
        assertLogged("INFO", "ServerProcess", "stopped, exit code 0");

        manager.delete(server, manager.inspectFiles(server));
        assertLogged("INFO", "ServerManager", "deleted with its files");
    }

    @Test
    void logsWhyServerIsNotRestarted() throws Exception {
        server.start();
        for (int crash = 1; crash <= 4; crash++) {
            int restarts = crash - 1;
            await(() -> server.process().automaticRestarts() == restarts);
            awaitRunning();
            server.process().send("crash");
            int crashes = crash;
            await(() -> server.process().crashes() == crashes);
        }
        assertEquals(ServerState.CRASHED, server.process().state());
        assertLogged("INFO", "ServerProcess", "automatic restart 3 of 3");
        assertLogged("INFO", "ServerProcess", "no automatic restart, too many crashes in a row");

        server.start();
        awaitRunning();
        server.process().send("java.lang.UnsupportedClassVersionError");
        server.process().send("ignore saves");
        assertFalse(server.process().save(Duration.ofMillis(100)));
        assertLogged("DEBUG", "ServerProcess", "did not confirm that its world is saved");
        server.process().send("crash");
        await(() -> server.process().state() == ServerState.CRASHED);
        assertLogged("WARN", "ServerProcess", "crashed, exit code 3, needs a newer Java");
        assertEquals(1, count("too many crashes in a row"));

        server.start();
        awaitRunning();
        server.process().kill();
        assertLogged("INFO", "ServerProcess", "forced to stop");
    }

    /**
     * Their work runs on the same thread of a pool and, for the output, on threads of their own.
     */
    @Test
    void separatesServersThatRunAtTheSameTime() throws Exception {
        String otherId = "b7d04e52";
        Path otherFolder = Files.createDirectory(home.resolve("Other folder of Anna"));
        Server other = manager.add(new ServerProfile(
                otherId + "-0000-4000-8000-000000000000", "Other server of Anna", otherFolder.toString(),
                FakeServer.createJar(otherFolder).getFileName().toString(), 512, 512, "", "", "", false, false, false
        ));
        Eula.setAccepted(otherFolder, true);
        Files.writeString(Files.createDirectory(otherFolder.resolve("world")).resolve("level.dat"), "world");
        manager.updateBackups(server, new BackupSchedule(1, 1));
        manager.updateBackups(other, new BackupSchedule(1, 1));
        BackupScheduler scheduler = new BackupScheduler(Clock.systemDefaultZone(), Duration.ofNanos(1));
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            for (Server started : List.of(server, other)) {
                pool.submit(() -> {
                    started.start();
                    return null;
                }).get();
            }
            awaitRunning();
            await(() -> other.process().state() == ServerState.RUNNING);
            // Never backed up before, so both are due.
            for (Server due : List.of(server, other)) {
                due.automaticBackups().setLastAttempt(null);
                due.automaticBackups().setSchedule(new BackupSchedule(1, 1));
            }
            pool.submit(() -> {
                scheduler.check(List.of(server, other));
                return null;
            }).get();
            assertNull(pool.submit(() -> MDC.get("server")).get());
            pool.submit(() -> assertThrows(IOException.class, () -> WorldBackup.restore(
                    stopped(other), otherFolder.resolve("backups/missing.zip")
            ))).get();
            assertNull(pool.submit(() -> MDC.get("server")).get());
        } finally {
            other.process().kill();
            await(() -> !other.process().state().isActive());
        }
        server.process().send("crash");
        await(() -> server.process().automaticRestarts() == 1);
        for (String id : List.of(ID, otherId)) {
            assertLogged(id, "INFO", "ServerProcess", "started, process ");
            assertLogged(id, "INFO", "ServerProcess", "ready");
            assertLogged(id, "DEBUG", "ServerProcess", "saved its world");
            assertLogged(id, "INFO", "WorldBackup", "created the automatic backup auto-");
        }
        assertLogged(otherId, "WARN", "WorldBackup", "the backup was not restored: java.nio.file.NoSuchFileException");
        assertLogged(otherId, "INFO", "ServerProcess", "stopped, exit code 0");
        assertLogged(ID, "WARN", "ServerProcess", "crashed, exit code 3");
        String text = log.read();
        assertFalse(text.contains("Server " + otherId + ": crashed"), text);
        assertNull(MDC.get("server"));
    }

    private static Server stopped(Server running) throws InterruptedException {
        running.process().stop();
        await(() -> !running.process().state().isActive());
        return running;
    }

    @Test
    void logsFailedRestart() throws Exception {
        server.start();
        awaitRunning();
        Eula.setAccepted(folder, false);
        server.process().send("crash");
        await(() -> server.process().state() == ServerState.CRASHED);
        assertLogged("WARN", "ServerProcess", "the restart failed: error.eula");
    }

    @Test
    void logsBackups() throws Exception {
        Path backup = WorldBackup.create(server);
        assertLogged("INFO", "WorldBackup", "created the backup " + backup.getFileName());
        Path renamed = Files.move(backup, backup.resolveSibling("World of Anna.zip"));
        WorldBackup.restore(server, renamed);
        assertLogged("INFO", "WorldBackup", "restored the backup (name chosen by the user)");
        WorldBackup.restoreAndDeleteCurrent(server, renamed);
        assertLogged(
                "INFO", "WorldBackup",
                "restored the backup (name chosen by the user) without keeping the replaced world"
        );
        WorldBackup.delete(server, renamed);
        assertLogged("INFO", "WorldBackup", "deleted the backup (name chosen by the user)");

        assertThrows(IOException.class, () -> WorldBackup.restore(server, renamed));
        assertLogged("WARN", "WorldBackup", "the backup was not restored: java.nio.file.NoSuchFileException");
        assertThrows(UserException.class, () -> WorldBackup.delete(server, folder.resolve("world")));
        assertLogged("WARN", "WorldBackup", "the backup was not deleted: error.backup.unknown");
        Files.delete(folder.resolve("world/level.dat"));
        assertThrows(UserException.class, () -> WorldBackup.create(server));
        assertLogged("WARN", "WorldBackup", "the backup failed: error.backup.no-world");
    }

    @Test
    void logsAutomaticBackups() throws Exception {
        BackupScheduler scheduler = new BackupScheduler(Clock.systemDefaultZone(), Duration.ofNanos(1));
        manager.updateBackups(server, new BackupSchedule(1, 1));
        server.start();
        awaitRunning();
        assertNotNull(WorldBackup.createAutomatic(server, Clock.systemDefaultZone()));
        assertLogged("DEBUG", "ServerProcess", "saved its world");
        assertLogged("INFO", "WorldBackup", "created the automatic backup auto-");
        assertNotNull(WorldBackup.createAutomatic(server, Clock.systemDefaultZone()));
        assertLogged("INFO", "WorldBackup", "deleted old automatic backups: 1");

        for (Path file : List.of(folder.resolve("world/level.dat"), folder.resolve("world"))) {
            Files.delete(file);
        }
        server.automaticBackups().setLastAttempt(null);
        server.automaticBackups().setSchedule(new BackupSchedule(1, 1));
        try (var backups = Files.list(folder.resolve("backups"))) {
            for (Path file : backups.toList()) {
                Files.delete(file);
            }
        }
        scheduler.check(List.of(server));
        assertLogged("WARN", "BackupScheduler", "the automatic backup failed: error.backup.no-world");
    }

    @Test
    void logsUnexpectedErrorsOfChecksOnce() throws Exception {
        BackupScheduler scheduler = new BackupScheduler(Clock.systemDefaultZone(), Duration.ofNanos(1));
        ServerProfile valid = server.profile();
        manager.updateBackups(server, new BackupSchedule(1, 1));
        String message = "the check for automatic backups failed";
        // No system accepts this folder, and the message of the exception contains it.
        ServerProfile broken = valid.withPaths(folder + "\0", "");
        server.setProfile(broken);
        for (int i = 0; i < 3; i++) {
            scheduler.check(List.of(server));
        }
        assertLogged("ERROR", "BackupScheduler", message);
        assertEquals(1, count(message));
        // It is new again after a check without it.
        server.setProfile(valid);
        scheduler.check(List.of(server));
        server.setProfile(broken);
        scheduler.check(List.of(server));
        assertEquals(2, count(message));
        server.setProfile(valid);

        try (TestTimer timer = new TestTimer()) {
            scheduler.start(timer, () -> {
                throw new IllegalStateException("Server of Anna");
            });
            for (int i = 0; i < 3; i++) {
                timer.check().get();
            }
            timer.shutdown();
        }
        assertEquals(1, count("The check for automatic backups failed"));
    }

    private long count(String message) throws IOException {
        return log.read().lines().filter(line -> line.contains(message)).count();
    }

    @Test
    void logsRemovalFromList() throws Exception {
        manager.remove(server);
        assertLogged("INFO", "ServerManager", "removed from the list, its files stay");
        assertTrue(Files.exists(folder));
    }

    /**
     * A folder that disappears or a full disk must not stop a server.
     */
    @Test
    void worksAfterLogWasClosed() throws Exception {
        String text = log.read();
        log.close();
        server.start();
        awaitRunning();
        assertEquals(text, log.read());
    }
}
