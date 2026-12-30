package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.DataFolder;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.files.PropertiesFile;
import io.github.justedlev.spawnhelm.files.ServerArchive;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class ServerTransferTest {

    private static final int RAM_LIMIT = 4096;
    private static final TransferProgress IGNORED = share -> {
    };

    @TempDir
    Path temporary;

    private AppStorage storage;
    private ServerManager manager;
    private Server original;
    private Path file;
    /**
     * Neither this folder nor the one around it exists.
     */
    private Path target;

    @BeforeEach
    void setUp() throws Exception {
        storage = AppStorage.inHome(temporary.resolve("home"));
        manager = new ServerManager(storage, Configuration.defaults().servers());
        Path folder = Files.createDirectory(temporary.resolve("First"));
        Eula.setAccepted(folder, true);
        Files.writeString(folder.resolve("server.properties"), "motd=Hi\nserver-port=25570\n");
        ServerProfile profile = ServerProfile.create("First", FakeServer.createJar(folder));
        original = manager.add(new ServerProfile(
                profile.id(),
                "First",
                profile.directory(),
                profile.jarName(),
                1024,
                2048,
                ProcessHandle.current().info().command().orElse(""),
                "-Da=b",
                "--x",
                false,
                true,
                true
        ));
        manager.updateBackups(
                original,
                BackupSchedule.daily(LocalTime.of(3, 30), 4, Instant.parse("2024-01-01T00:00:00Z"))
        );
        file = temporary.resolve("First.zip");
        target = temporary.resolve("new/Second");
    }

    @AfterEach
    void tearDown() throws Exception {
        manager.killAll();
        while (manager.hasActiveServers()) {
            Thread.sleep(20);
        }
    }

    private void export() throws Exception {
        ServerTransfer.exportTo(original, new ServerArchive.Parts(false, false), file, IGNORED);
    }

    private Server importServer(int ramLimit, TransferProgress progress) throws Exception {
        return ServerTransfer.importFrom(
                ServerArchive.read(file),
                manager,
                "Second",
                target,
                ramLimit,
                progress
        );
    }

    private Map<String, String> properties() throws IOException {
        return PropertiesFile.read(target.resolve("server.properties"));
    }

    @Test
    void importedServerKeepsItsSettings() throws Exception {
        export();
        Instant before = Instant.now();
        Server server = importServer(RAM_LIMIT, IGNORED);

        ServerProfile old = original.profile();
        ServerProfile profile = server.profile();
        assertNotEquals(old.id(), profile.id());
        assertEquals(
                new ServerProfile(
                        profile.id(),
                        "Second",
                        target.toString(),
                        old.jarName(),
                        1024,
                        2048,
                        "",
                        "-Da=b",
                        "--x",
                        false,
                        true,
                        true
                ),
                profile
        );
        BackupSchedule schedule = server.automaticBackups().schedule();
        assertEquals(LocalTime.of(3, 30), schedule.time());
        assertEquals(4, schedule.keep());
        assertFalse(schedule.since().isBefore(before));
        assertEquals("Hi", properties().get("motd"));

        // Everything is saved, and nothing runs or stays busy.
        ServerManager reloaded = new ServerManager(storage, Configuration.defaults().servers());
        assertEquals(List.of(old, profile), reloaded.servers().stream().map(Server::profile).toList());
        assertEquals(schedule, reloaded.servers().getLast().automaticBackups().schedule());
        assertFalse(manager.hasUnfinishedWork());
    }

    @Test
    void everybodyHasToAcceptTheEula() throws Exception {
        export();
        importServer(RAM_LIMIT, IGNORED);
        assertFalse(Eula.isAccepted(target));
        assertTrue(Eula.isAccepted(original.profile().directoryPath()));
    }

    @Test
    void occupiedPortIsReplaced() throws Exception {
        export();
        importServer(RAM_LIMIT, IGNORED);
        assertEquals("25565", properties().get("server-port"));
    }

    @ParameterizedTest
    @CsvSource({"25570, 25570", "0, 0", "70000, 25565", "-1, 25565"})
    void freePortStays(String exported, String expected) throws Exception {
        setProperty("server-port", exported);
        export();
        setProperty("server-port", "25580");
        importServer(RAM_LIMIT, IGNORED);
        assertEquals(expected, properties().get("server-port"));
    }

    @ParameterizedTest
    @CsvSource({"203.0.113.7, ''", "my.computer, ''", "127.0.0.1, 127.0.0.1", "0.0.0.0, 0.0.0.0"})
    void addressOfAnotherComputerIsRemoved(String exported, String expected) throws Exception {
        setProperty("server-ip", exported);
        export();
        importServer(RAM_LIMIT, IGNORED);
        assertEquals(expected, properties().get("server-ip"));
    }

    private void setProperty(String key, String value) throws IOException {
        PropertiesFile.update(
                original.profile().directoryPath().resolve("server.properties"),
                Map.of(key, value)
        );
    }

    @Test
    void tooMuchMemoryIsLowered() throws Exception {
        export();
        ServerProfile profile = importServer(768, IGNORED).profile();
        assertEquals(768, profile.minRamMb());
        assertEquals(768, profile.maxRamMb());
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 0.1, 1})
    void canceledImportLeavesNothing(double cancelAt) throws Exception {
        export();
        assertThrows(
                InterruptedIOException.class,
                () -> importServer(
                        RAM_LIMIT,
                        share -> {
                            if (share >= cancelAt) {
                                throw new InterruptedIOException();
                            }
                        }
                )
        );
        assertNothingImported();
    }

    @Test
    void failedImportLeavesNothing() throws Exception {
        export();
        ServerArchive archive = ServerArchive.read(file);
        byte[] content = Files.readAllBytes(file);
        content[content.length / 2] ^= 1;
        Files.write(file, content);
        assertThrows(
                UserException.class,
                () -> ServerTransfer.importFrom(archive, manager, "Second", target, RAM_LIMIT, IGNORED)
        );
        assertNothingImported();
    }

    @Test
    void importThatCannotBeSavedLeavesNothing() throws Exception {
        export();
        // A folder that is not empty cannot be replaced by the list of servers.
        Path list = DataFolder.of(temporary.resolve("home")).resolve("servers.json");
        Path saved = Files.move(list, temporary.resolve("saved.json"));
        Files.createDirectories(list.resolve("blocked"));
        assertThrows(IOException.class, () -> importServer(RAM_LIMIT, IGNORED));
        Files.delete(list.resolve("blocked"));
        Files.delete(list);
        Files.move(saved, list);
        assertNothingImported();
    }

    private void assertNothingImported() throws Exception {
        assertFalse(Files.exists(target.getParent()));
        assertEquals(List.of(original), manager.servers());
        assertEquals(List.of(original.profile()), storage.loadServers());
    }

    @Test
    void importKeepsFilesInUsedFolder() throws Exception {
        export();
        Files.createDirectories(target);
        Files.writeString(target.resolve("mine.txt"), "mine");
        assertEquals(
                "error.folder.exists",
                assertThrows(UserException.class, () -> importServer(RAM_LIMIT, IGNORED)).key()
        );
        assertEquals("mine", Files.readString(target.resolve("mine.txt")));

        // An empty folder of the user stays after a failure.
        Files.delete(target.resolve("mine.txt"));
        assertThrows(
                InterruptedIOException.class,
                () -> importServer(
                        RAM_LIMIT,
                        share -> {
                            throw new InterruptedIOException();
                        }
                )
        );
        assertTrue(Files.isDirectory(target));
    }

    @Test
    void exportsOnlyStoppedServer() throws Exception {
        original.whileStopped(() -> {
            assertEquals("error.server.busy", assertThrows(UserException.class, this::export).key());
            return null;
        });
        original.start();
        assertEquals("error.server.running", assertThrows(UserException.class, this::export).key());
        assertFalse(Files.exists(file));
        original.process().kill();
        while (original.process().state().isActive()) {
            Thread.sleep(20);
        }
        ServerTransfer.exportTo(
                original,
                new ServerArchive.Parts(true, true),
                file,
                share -> assertTrue(original.isBusy())
        );
        assertFalse(original.isBusy());
    }
}
