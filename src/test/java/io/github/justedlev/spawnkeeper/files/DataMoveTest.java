package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Moves the files of version 1.2.0 and earlier, and the settings when the installation folder changes.
 */
class DataMoveTest {

    private static final String SERVERS = "servers.json";
    private static final String BACKUPS = "backups.json";
    private static final String SETTINGS = "settings.json";
    private static final String PROPERTIES = "spawnkeeper.properties";
    private static final String RUSSIAN = "{\"language\":\"ru\"}";
    private static final String GERMAN = "{\"language\":\"de\"}";
    private static final List<String> ALL = List.of(BACKUPS, SERVERS, SETTINGS, PROPERTIES);

    @TempDir
    Path home;

    private Path old;
    private Path data;
    private Path installation;

    @BeforeEach
    void createFolders() throws IOException {
        old = home.resolve(".spawnkeeper");
        data = home.resolve("Spawnkeeper");
        installation = Files.createDirectory(home.resolve("installation"));
    }

    @Test
    void movesEverythingWithoutInstallationFolder() throws Exception {
        String list = writeOldFiles();
        write(old.resolve("latest.log"), "log");
        write(old.resolve("spawnkeeper.lock"), "");
        AppStorage storage = AppStorage.inHome(home);
        assertEquals(List.of(), start(storage));

        assertEquals(List.of("latest.log"), names(old));
        assertEquals(list, Files.readString(data.resolve(SERVERS)));
        assertEquals(sorted(BACKUPS, SERVERS, SETTINGS, "spawnkeeper.lock", PROPERTIES), names(data));
        assertEquals("One", storage.loadServers().getFirst().name());
        assertEquals("ru", storage.loadSettings().language());
        assertEquals(data.resolve(PROPERTIES), storage.configurationFile());
        // The next start finds nothing to do.
        Map<String, String> before = files();
        assertEquals(List.of(), start(AppStorage.inHome(home)));
        assertEquals(before, files());
    }

    @Test
    void keepsSettingsInInstallationFolder() throws Exception {
        writeOldFiles();
        AppStorage storage = installed();
        assertEquals(List.of(), start(storage));
        assertFalse(Files.exists(old));
        assertEquals(sorted(BACKUPS, SERVERS, "spawnkeeper.lock"), names(data));
        assertEquals(List.of(SETTINGS, PROPERTIES), names(installation));

        storage.saveSettings(storage.loadSettings().withLanguage("de"));
        AppStorage next = installed();
        assertEquals("de", next.loadSettings().language());
        start(next);
        assertEquals("de", next.loadSettings().language());
        assertEquals(installation.resolve(PROPERTIES), next.configurationFile());
        assertFalse(Files.exists(data.resolve(SETTINGS)));
    }

    @Test
    void usesHomeFolderIfInstallationFolderIsReadOnly() throws Exception {
        writeOldFiles();
        // Nothing can be created in a file, also by administrators.
        Files.delete(installation);
        Files.createFile(installation);
        AppStorage storage = installed();
        assertEquals(List.of(), start(storage));
        assertEquals("ru", storage.loadSettings().language());
        storage.saveSettings(storage.loadSettings().withLanguage("de"));
        assertTrue(Files.readString(data.resolve(SETTINGS)).contains("\"de\""));
        assertEquals(data.resolve(PROPERTIES), storage.configurationFile());
    }

    @Test
    void newInstallationCreatesNothingInOldFolder() throws Exception {
        AppStorage storage = installed();
        assertEquals(List.of(), start(storage));
        assertFalse(Files.exists(old));
        assertEquals(List.of(), storage.loadServers());
        assertEquals(List.of(), names(installation));
        storage.saveSettings(storage.loadSettings());
        assertEquals(List.of(SETTINGS), names(installation));
    }

    /**
     * Fails before each file in turn, so all states that an interruption can leave are tried.
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void continuesAfterInterruption(int failing) throws Exception {
        String list = writeOldFiles();
        AtomicInteger count = new AtomicInteger();
        DataMove move = new DataMove(old, data, null, (temporary, target) -> {
            if (count.incrementAndGet() == failing) {
                throw new IOException("interrupted");
            }
            SafeFiles.ATOMIC.replace(temporary, target);
        });
        assertEquals("error.data.move", assertThrows(UserException.class, move::run).key());
        for (String name : ALL) {
            assertTrue(Files.exists(old.resolve(name)) != Files.exists(data.resolve(name)), name);
        }

        AppStorage storage = AppStorage.inHome(home);
        start(storage);
        assertFalse(Files.exists(old));
        assertEquals(list, Files.readString(data.resolve(SERVERS)));
        assertEquals("ru", storage.loadSettings().language());
        assertEquals("console.lines=300", Files.readString(storage.configurationFile()));
        assertEquals("{}", Files.readString(data.resolve(BACKUPS)));
    }

    @Test
    void deletesOriginalsAfterInterruptedCopy() throws Exception {
        writeOldFiles();
        for (String name : ALL) {
            Path target = (name.equals(SETTINGS) || name.equals(PROPERTIES) ? installation : data).resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(old.resolve(name), target);
        }
        assertEquals(List.of(), start(installed()));
        assertFalse(Files.exists(old));
        assertEquals(List.of(SETTINGS, PROPERTIES), names(installation));
    }

    /**
     * A copy that cannot be trusted must not lead to the deletion of the original.
     */
    @Test
    void keepsOriginalOfDamagedCopy() throws Exception {
        String list = writeOldFiles();
        DataMove move = new DataMove(
                old, data, null, (temporary, target) -> Files.writeString(target, "damaged by the disk")
        );
        assertEquals("error.data.move", assertThrows(UserException.class, move::run).key());
        assertEquals(list, Files.readString(old.resolve(SERVERS)));
    }

    @ParameterizedTest
    @ValueSource(strings = {SERVERS, BACKUPS})
    void refusesTwoDifferentLists(String name) throws Exception {
        writeOldFiles();
        write(data.resolve(name), "[ ]");
        write(data.resolve("spawnkeeper.lock"), "");
        write(old.resolve("spawnkeeper.lock"), "");
        Map<String, String> before = files();
        AppStorage storage = installed();
        UserException error = assertThrows(UserException.class, () -> start(storage));
        assertEquals("error.data.twice", error.key());
        assertEquals(List.of(old.resolve(name), data.resolve(name)), List.of(error.arguments()));
        assertEquals(before, files());
        // The error is shown in the language of the user.
        assertEquals("ru", storage.loadSettings().language());

        // What the message asks for.
        Files.move(data.resolve(name), home.resolve("unused.json"));
        start(installed());
        assertFalse(Files.exists(old));
    }

    @Test
    void refusesListThatCannotBeRead() throws Exception {
        writeOldFiles();
        // Reading a folder fails on every system, also for administrators.
        Files.delete(old.resolve(SERVERS));
        Files.createDirectory(old.resolve(SERVERS));
        AppStorage storage = AppStorage.inHome(home);
        assertEquals("error.data.move", assertThrows(UserException.class, () -> start(storage)).key());
        assertFalse(Files.exists(data.resolve(SERVERS)));
    }

    @Test
    void refusesListBehindMissingDrive() throws Exception {
        writeOldFiles();
        Files.delete(old.resolve(SERVERS));
        link(old.resolve(SERVERS), home.resolve("missing drive/servers.json"));
        assertEquals(
                "error.data.move", assertThrows(UserException.class, () -> start(AppStorage.inHome(home))).key()
        );
        Files.move(old.resolve(SERVERS), data.resolve(SERVERS));
        assertThrows(IOException.class, () -> AppStorage.inHome(home).loadServers());
    }

    @Test
    void refusesOldFolderWithoutAccess() throws Exception {
        String list = writeOldFiles();
        assumeTrue(old.toFile().setWritable(false) && !Files.isWritable(old), "Needs file permissions");
        try {
            assertEquals(
                    "error.data.read-only",
                    assertThrows(UserException.class, () -> start(AppStorage.inHome(home))).key()
            );
        } finally {
            assertTrue(old.toFile().setWritable(true));
        }
        assertEquals(list, Files.readString(old.resolve(SERVERS)));
        assertEquals(sorted(BACKUPS, SERVERS, SETTINGS, PROPERTIES), names(old));
    }

    /**
     * Deleting the "old" file would delete the only one.
     */
    @Test
    void recognizesLinkedFolder() throws Exception {
        String list = writeOldFiles();
        Files.move(old, data);
        link(old, data);
        for (int count = 0; count < 2; count++) {
            start(AppStorage.inHome(home));
            assertEquals(list, Files.readString(data.resolve(SERVERS)));
        }
        assertEquals("ru", AppStorage.inHome(home).loadSettings().language());
    }

    @Test
    void recognizesLinkedFiles() throws Exception {
        String list = writeOldFiles();
        Files.createDirectory(data);
        for (String name : ALL) {
            Files.move(old.resolve(name), data.resolve(name));
            link(old.resolve(name), data.resolve(name));
        }
        start(AppStorage.inHome(home));
        assertEquals(list, Files.readString(data.resolve(SERVERS)));
        assertEquals(RUSSIAN, Files.readString(data.resolve(SETTINGS)));
    }

    @Test
    void followsInstallationFolderThatBecomesWritable() throws Exception {
        write(data.resolve(SETTINGS), GERMAN);
        write(data.resolve(PROPERTIES), "console.lines=500");
        write(installation.resolve(PROPERTIES), "console.lines=400");
        AppStorage storage = installed();
        // Also before the move.
        assertEquals(data.resolve(PROPERTIES), storage.configurationFile());
        assertEquals(1, start(storage).size());
        assertEquals("de", storage.loadSettings().language());
        assertEquals(List.of("spawnkeeper.lock"), names(data));
        assertEquals("console.lines=500", Files.readString(storage.configurationFile()));
        // Nothing that the user has written is lost.
        assertEquals("console.lines=400", Files.readString(installation.resolve(PROPERTIES + ".old")));
    }

    @Test
    void followsInstallationFolderThatBecomesReadOnly() throws Exception {
        write(installation.resolve(SETTINGS), GERMAN);
        assumeTrue(
                installation.toFile().setWritable(false) && !Files.isWritable(installation), "Needs file permissions"
        );
        try {
            AppStorage storage = installed();
            assertEquals(List.of(), start(storage));
            assertEquals("de", storage.loadSettings().language());
            storage.saveSettings(storage.loadSettings().withLanguage("ru"));
            assertEquals(GERMAN, Files.readString(installation.resolve(SETTINGS)));
        } finally {
            assertTrue(installation.toFile().setWritable(true));
        }
        AppStorage writable = installed();
        start(writable);
        assertEquals("ru", writable.loadSettings().language());
        assertFalse(Files.exists(data.resolve(SETTINGS)));
    }

    /**
     * An administrator can have started the application once, whose settings are then in the installation folder.
     */
    @Test
    void prefersSettingsOfUserInReadOnlyInstallation() throws Exception {
        writeOldFiles();
        write(installation.resolve(SETTINGS), GERMAN);
        assumeTrue(
                installation.toFile().setWritable(false) && !Files.isWritable(installation), "Needs file permissions"
        );
        try {
            AppStorage storage = installed();
            start(storage);
            assertEquals("ru", storage.loadSettings().language());
        } finally {
            assertTrue(installation.toFile().setWritable(true));
        }
    }

    /**
     * The installation folder accepts new files, but not this one.
     */
    @Test
    void usesHomeFolderIfSettingsCannotBeMoved() throws Exception {
        writeOldFiles();
        write(installation.resolve(PROPERTIES).resolve("file"), "a folder with this name");
        AppStorage storage = installed();
        assertEquals(1, start(storage).size());
        assertEquals("ru", storage.loadSettings().language());
        assertEquals("console.lines=300", Files.readString(data.resolve(PROPERTIES)));
        assertEquals(data.resolve(PROPERTIES), storage.configurationFile());
        storage.saveSettings(storage.loadSettings().withLanguage("de"));
        assertEquals("de", installed().loadSettings().language());
    }

    @Test
    void ignoresSettingsOfReopenedOldVersion() throws Exception {
        write(installation.resolve(SETTINGS), RUSSIAN);
        write(old.resolve(SETTINGS), GERMAN);
        AppStorage storage = installed();
        assertEquals(1, start(storage).size());
        assertEquals("ru", storage.loadSettings().language());
        assertEquals(GERMAN, Files.readString(old.resolve(SETTINGS)));
    }

    @Test
    void portableVersionDoesNotMoveAnything() throws Exception {
        writeOldFiles();
        Map<String, String> before = files();
        AppStorage storage = AppStorage.portable(home.resolve("portable"));
        assertEquals(List.of(), start(storage));
        assertEquals(List.of(), storage.loadServers());
        storage.saveSettings(storage.loadSettings());
        storage.saveServers(List.of());
        assertEquals(sorted(SERVERS, SETTINGS, "spawnkeeper.lock"), names(home.resolve("portable/data")));
        Map<String, String> after = files();
        after.keySet().removeIf(name -> name.startsWith("portable"));
        assertEquals(before, after);
    }

    @ParameterizedTest
    @ValueSource(strings = {SERVERS, BACKUPS, SETTINGS, PROPERTIES, "spawnkeeper.lock"})
    void reportsServerWithNameOfDataFile(String name) throws Exception {
        writeOldFiles();
        write(data.resolve(name).resolve("server.properties"), "motd=A");
        Map<String, String> before = files();
        UserException error = assertThrows(UserException.class, () -> start(installed()));
        assertEquals("error.data.blocked", error.key());
        assertEquals(List.of(data.resolve(name)), List.of(error.arguments()));
        assertEquals(before, files());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"logs", "Logs", "LOGS", "spawnkeeper-logs", "spawnkeeper.properties", "Settings.JSON",
                    "spawnkeeper.lock", "."}
    )
    void refusesServerInPlaceOfOwnFiles(String name) throws Exception {
        AppStorage storage = AppStorage.inHome(home);
        ServerManager manager = new ServerManager(storage, Configuration.defaults().servers());
        Path folder = Files.createDirectories(data.resolve(name));
        ServerProfile profile = ProfileFactory.create("A", folder.resolve("server.jar"));
        assertEquals(
                "error.folder.reserved", assertThrows(UserException.class, () -> manager.add(profile)).key()
        );
        Server other = manager.add(ProfileFactory.create("B", data.resolve("other/server.jar")));
        ServerProfile moved = other.profile().withPaths(folder.toString(), "");
        assertThrows(UserException.class, () -> manager.update(other, moved));

        // An older version allowed it.
        storage.saveServers(List.of(profile));
        ServerManager next = new ServerManager(storage, Configuration.defaults().servers());
        Server server = next.servers().getFirst();
        next.update(server, ProfileFactory.create("Renamed", folder.resolve("server.jar")));
        assertEquals("Renamed", storage.loadServers().getFirst().name());
    }

    @Test
    void allowsOtherFolders() {
        AppStorage storage = AppStorage.inHome(home);
        for (String name : List.of("Spawnkeeper/log", "Spawnkeeper/a/logs", "logs", "Spawnkeeper/servers")) {
            assertFalse(storage.isReserved(home.resolve(name)), name);
        }
        AppStorage portable = AppStorage.portable(home);
        assertFalse(portable.isReserved(home.resolve("servers/logs")));
        assertTrue(portable.isReserved(home.resolve("data/logs")));
    }

    @Test
    void protectsAllFolders() {
        List<Path> folders = installed().protectedFolders();
        assertTrue(folders.containsAll(List.of(old, data, installation, home)), folders::toString);
    }

    private AppStorage installed() {
        return AppStorage.installed(home, installation);
    }

    private static List<String> start(AppStorage storage) throws UserException {
        storage.checkWritable();
        storage.lock();
        try {
            return storage.moveFiles();
        } finally {
            storage.unlock();
        }
    }

    /**
     * Returns the list of servers.
     */
    private String writeOldFiles() throws IOException {
        // The format of the file did not change.
        Path other = home.resolve("other");
        AppStorage storage = AppStorage.inHome(other);
        storage.saveServers(List.of(ProfileFactory.create("One", home.resolve("One/server.jar"))));
        String list = Files.readString(other.resolve("Spawnkeeper").resolve(SERVERS));
        FileTree.delete(other, new ArrayList<>());
        write(old.resolve(SERVERS), list);
        write(old.resolve(BACKUPS), "{}");
        write(old.resolve(SETTINGS), RUSSIAN);
        write(old.resolve(PROPERTIES), "console.lines=300");
        return list;
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void link(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException e) {
            assumeTrue(false, "Links need a right that Windows does not give every user");
        }
    }

    private static List<String> sorted(String... names) {
        return Stream.of(names).sorted().toList();
    }

    private static List<String> names(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private Map<String, String> files() throws IOException {
        try (Stream<Path> files = Files.walk(home)) {
            return files.filter(Files::isRegularFile).collect(Collectors.toMap(
                    file -> home.relativize(file).toString(), DataMoveTest::read, (a, b) -> a, TreeMap::new
            ));
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
