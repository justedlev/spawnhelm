package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.Backups.Backup;
import io.github.justedlev.spawnhelm.files.Backups.Kind;
import io.github.justedlev.spawnhelm.files.DataFolder;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The backups of a server as the window uses them, but without a window.
 */
@Timeout(60)
class ServerBackupsTest {

    private static final Instant NOW = Instant.parse("2026-01-02T00:00:00Z");

    @TempDir
    Path home;
    @TempDir
    Path servers;

    private Path directory;
    private Path level;
    private ServerManager manager;
    private Server server;
    private ServerBackups backups;

    @BeforeEach
    void setUp() throws Exception {
        manager = new ServerManager(AppStorage.inHome(home), Configuration.defaults().servers());
        backups = new ServerBackups(manager, Clock.fixed(NOW, ZoneOffset.UTC));
        directory = createFolder("First", "old");
        level = directory.resolve("world/level.dat");
        server = manager.add(ServerProfile.create("First", directory.resolve("my server.jar")));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.process().kill();
        awaitState(server, ServerState.STOPPED, ServerState.CRASHED);
    }

    private Path createFolder(String name, String world) throws IOException {
        Path folder = Files.createDirectory(servers.resolve(name));
        Files.writeString(Files.createDirectory(folder.resolve("world")).resolve("level.dat"), world);
        FakeServer.createJar(folder);
        Eula.setAccepted(folder, true);
        return folder;
    }

    private static void awaitState(Server server, ServerState... states) throws InterruptedException {
        while (!List.of(states).contains(server.process().state())) {
            Thread.sleep(20);
        }
    }

    private void start() throws Exception {
        server.start();
        awaitState(server, ServerState.RUNNING);
    }

    private void stop() throws Exception {
        server.process().stop();
        awaitState(server, ServerState.STOPPED);
    }

    private Backup createBackup() throws Exception {
        Path created = backups.create(server);
        return backups.list(server).stream().filter(backup -> backup.file().equals(created)).findFirst().orElseThrow();
    }

    private static void assertRefused(String key, Executable action) {
        assertEquals(key, assertThrows(UserException.class, action).key());
    }

    @Test
    void restoresWithBothChoicesAndDeletes() throws Exception {
        assertEquals(List.of(), backups.list(server));
        assertTrue(backups.last(server).isEmpty());
        assertEquals("world", backups.currentWorld(server));
        Backup backup = createBackup();
        assertEquals(Kind.ARCHIVE, backup.kind());
        assertEquals(backup.created(), backups.last(server).orElseThrow());

        Files.writeString(level, "current");
        backups.agreeToRestore(server, backup).keepCurrent();
        assertEquals("old", Files.readString(level));
        Backup replaced = backups.list(server).stream()
                .filter(found -> found.kind() == Kind.REPLACED_WORLD)
                .findFirst()
                .orElseThrow();
        assertEquals("current", Files.readString(replaced.file().resolve("world/level.dat")));

        Files.writeString(level, "current");
        assertEquals(List.of(), backups.agreeToRestore(server, backup).deleteCurrent());
        assertEquals("old", Files.readString(level));
        assertEquals(2, backups.list(server).size());

        backups.delete(server, replaced);
        assertEquals(List.of(backup), backups.list(server));
        backups.delete(server, backup);
        assertEquals(List.of(), backups.list(server));
        assertFalse(backups.snapshot(server).busy());
    }

    @Test
    void runningServerIsBackedUpButNotRestored() throws Exception {
        assertEquals(ServerState.STOPPED, backups.snapshot(server).state());
        start();
        assertEquals(ServerState.RUNNING, backups.snapshot(server).state());
        assertTrue(backups.allowsAutomatic(server));
        Backup backup = createBackup();
        Files.writeString(level, "current");
        ServerBackups.Restore agreed = backups.agreeToRestore(server, backup);
        assertRefused("error.backup.running", agreed::keepCurrent);
        assertRefused("error.backup.running", agreed::deleteCurrent);
        assertEquals("current", Files.readString(level));
        assertEquals(List.of(backup), backups.list(server));

        // It was not started again since, and stopping it is what the message asks for.
        stop();
        agreed.keepCurrent();
        assertEquals("old", Files.readString(level));
    }

    @Test
    void busyServerRefusesOtherWork() throws Exception {
        Backup backup = createBackup();
        ServerBackups.Restore agreed = backups.agreeToRestore(server, backup);
        server.whileStopped(() -> {
            assertTrue(backups.snapshot(server).busy());
            for (Executable work : List.<Executable>of(
                    () -> backups.create(server),
                    agreed::keepCurrent,
                    agreed::deleteCurrent,
                    () -> backups.delete(server, backup)
            )) {
                assertRefused("error.server.busy", work);
            }
            return null;
        });
        assertFalse(backups.snapshot(server).busy());
        assertEquals(List.of(backup), backups.list(server));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void refusesRestoreAfterStart(boolean startedBefore) throws Exception {
        if (startedBefore) {
            start();
            stop();
        }
        Backup backup = createBackup();
        ServerBackups.Restore agreed = backups.agreeToRestore(server, backup);
        start();
        stop();
        Files.writeString(level, "new");
        assertRefused("error.backup.changed", agreed::keepCurrent);
        assertRefused("error.backup.changed", agreed::deleteCurrent);
        assertEquals("new", Files.readString(level));
        assertEquals(List.of(backup), backups.list(server));

        backups.agreeToRestore(server, backup).deleteCurrent();
        assertEquals("old", Files.readString(level));
    }

    @Test
    void refusesRestoreIntoOtherFolder() throws Exception {
        Backup backup = createBackup();
        ServerBackups.Restore agreed = backups.agreeToRestore(server, backup);
        Path other = createFolder("Other", "other");
        manager.update(server, server.profile().withDirectory(other.toString()));
        assertRefused("error.backup.changed", agreed::keepCurrent);
        assertRefused("error.backup.changed", agreed::deleteCurrent);
        assertEquals("other", Files.readString(other.resolve("world/level.dat")));
        assertEquals("old", Files.readString(level));
        assertEquals(List.of(), backups.list(server));

        // Other settings do not matter.
        manager.update(server, server.profile().withDirectory(directory.toString()));
        agreed.keepCurrent();
    }

    /**
     * Reserving compares the folders of all servers, which can wait long for a slow drive.
     */
    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void refusesRestoreIfTheServerChangesWhileItIsReserved(boolean moved, boolean delete) throws Exception {
        Backup backup = createBackup();
        Files.writeString(level, "current");
        Path other = createFolder("Other", "other");
        Files.createDirectory(other.resolve("backups"));
        Server slow = new Server(
                server.profile(),
                Configuration.defaults().servers(),
                checked -> {
                    if (moved) {
                        checked.setProfile(checked.profile().withDirectory(other.toString()));
                    } else {
                        assertDoesNotThrow(() -> startAndStop(checked));
                    }
                }
        );
        ServerBackups.Restore agreed = backups.agreeToRestore(slow, backup);
        assertRefused("error.backup.changed", delete ? agreed::deleteCurrent : agreed::keepCurrent);
        assertEquals("current", Files.readString(level));
        assertEquals("other", Files.readString(other.resolve("world/level.dat")));
        assertFalse(slow.isBusy());
    }

    private static void startAndStop(Server server) throws Exception {
        server.process().start(server.profile());
        awaitState(server, ServerState.RUNNING);
        server.process().stop();
        awaitState(server, ServerState.STOPPED);
    }

    @Test
    void damagedBackupChangesNothing() throws Exception {
        Path file = Files.writeString(
                Files.createDirectory(directory.resolve("backups")).resolve("damaged.zip"),
                "damaged"
        );
        Backup backup = backups.list(server).getFirst();
        ServerBackups.Restore agreed = backups.agreeToRestore(server, backup);
        assertRefused("error.backup.damaged", agreed::deleteCurrent);
        assertRefused("error.backup.empty", agreed::keepCurrent);
        assertEquals("old", Files.readString(level));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList());
        }
        assertFalse(backups.snapshot(server).busy());
    }

    @Test
    void savesSchedule() throws Exception {
        ServerBackups.Snapshot before = backups.snapshot(server);
        assertEquals(BackupSchedule.OFF, before.schedule());
        assertNull(before.next());
        assertNull(before.result());
        assertFalse(before.working());

        BackupSchedule schedule = new BackupSchedule(6, 3);
        backups.changeSchedule(server, schedule);
        assertEquals(schedule, backups.snapshot(server).schedule());
        assertEquals(schedule, AppStorage.inHome(home).loadBackupSchedules().get(server.profile().id()));
        // A snapshot never changes.
        assertEquals(BackupSchedule.OFF, before.schedule());
    }

    @Test
    void keepsScheduleThatCannotBeReplaced() throws Exception {
        BackupSchedule schedule = new BackupSchedule(6, 3);
        backups.changeSchedule(server, schedule);
        var failed = new AutomaticBackups.Result(NOW, null, new IOException());
        server.automaticBackups().setResult(failed);
        // A folder that is not empty cannot be replaced by a file.
        Path file = DataFolder.of(home).resolve("backups.json");
        Files.delete(file);
        Files.createDirectories(file.resolve("folder"));
        assertThrows(IOException.class, () -> backups.changeSchedule(server, BackupSchedule.OFF));
        assertEquals(schedule, backups.snapshot(server).schedule());
        assertSame(failed, backups.snapshot(server).result());
        assertTrue(server.automaticBackups().hasProblem());
    }

    @Test
    void snapshotShowsAutomaticBackupsOfItsServer() throws Exception {
        Server other = manager.add(ServerProfile.create(
                "Other",
                createFolder("Other", "other").resolve("my server.jar")
        ));
        backups.changeSchedule(server, new BackupSchedule(6, 3));
        backups.changeSchedule(other, new BackupSchedule(12, 5));
        start();
        new BackupScheduler(Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(1)).check(manager.servers());

        ServerBackups.Snapshot current = backups.snapshot(server);
        Backup created = backups.list(server).getFirst();
        assertEquals(Kind.AUTOMATIC, created.kind());
        assertEquals(created.file(), current.result().created());
        // The window compares results by identity to find new ones.
        assertSame(current.result(), backups.snapshot(server).result());
        assertEquals(NOW.plus(Duration.ofHours(6)), current.next());

        ServerBackups.Snapshot stopped = backups.snapshot(other);
        assertEquals(new BackupSchedule(12, 5), stopped.schedule());
        assertNull(stopped.result());
        assertEquals(NOW, stopped.next());
        assertEquals(ServerState.STOPPED, stopped.state());
    }
}
