package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The folder of the log files, and what happens to those of version 1.2.0 and earlier.
 */
class LogFolderTest {

    private static final Logger LOG = LoggerFactory.getLogger(LogFolderTest.class);
    private static final String MARK = ".spawnkeeper-logs";

    @TempDir
    Path home;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void createsFolder(boolean portable) throws IOException {
        Path logs = data(portable).resolve("logs");
        for (int count = 0; count < 2; count++) {
            assertEquals(logs, storage(portable).logDirectory());
            assertEquals(List.of(MARK), names(logs));
        }
        assertEquals(List.of("logs"), names(data(portable)));
    }

    @Test
    void keepsFolderWithLogFiles() throws IOException {
        Path logs = storage(false).logDirectory();
        // The user can choose any name.
        write(logs.resolve("my log.txt"), "log");
        write(logs.resolve("copy/latest.log"), "log");
        assertEquals(logs, storage(false).logDirectory());
    }

    @Test
    void usesEmptyFolder() throws IOException {
        Path logs = Files.createDirectories(data(false).resolve("logs"));
        assertEquals(logs, storage(false).logDirectory());
    }

    /**
     * Minecraft uses the same names as the log, so they do not show whose folder it is.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void neverUsesFolderOfUser(boolean portable) throws IOException {
        Path logs = data(portable).resolve("logs");
        List<String> files = List.of("latest.log", "latest.log.1", "latest.log.9", "spawnkeeper-2020-01-15-1.log.gz");
        for (String file : files) {
            write(logs.resolve(file), "user");
        }
        Path other = storage(portable).logDirectory();
        assertEquals(data(portable).resolve("spawnkeeper-logs"), other);
        assertEquals(other, storage(portable).logDirectory());
        try (LogFile log = LogFile.start(other, "logging.file-size-kb=64")) {
            for (int i = 0; i < 300; i++) {
                LOG.info("x".repeat(200));
            }
            assertTrue(log.read().contains("xxx"));
        }
        assertEquals(files, names(logs));
        for (String file : files) {
            assertEquals("user", Files.readString(logs.resolve(file)));
        }
    }

    /**
     * The folder can be missing for a moment, for example while the user restores a backup.
     */
    @ParameterizedTest
    @ValueSource(strings = {"logs", "logs/A"})
    void leavesPlaceOfMissingServer(String folder) throws IOException {
        AppStorage storage = storage(false);
        storage.saveServers(List.of(ProfileFactory.create("A", data(false).resolve(folder).resolve("server.jar"))));
        assertEquals(data(false).resolve("spawnkeeper-logs"), storage.logDirectory());
        assertFalse(Files.exists(data(false).resolve("logs")));
    }

    @Test
    void leavesFolderOfLinkedServer() throws IOException {
        Path server = Files.createDirectories(home.resolve("server"));
        AppStorage storage = storage(false);
        storage.saveServers(List.of(ProfileFactory.create("A", server.resolve("server.jar"))));
        link(data(false).resolve("logs"), server);
        assertEquals(data(false).resolve("spawnkeeper-logs"), storage.logDirectory());
        assertEquals(List.of(), names(server));
    }

    @Test
    void needsNoReadableListOfServers() throws IOException {
        write(data(false).resolve("servers.json"), "damaged");
        assertEquals(data(false).resolve("logs"), storage(false).logDirectory());
    }

    @Test
    void reportsThatNoFolderCanBeUsed() throws IOException {
        write(data(false).resolve("logs"), "file");
        assertEquals(data(false).resolve("spawnkeeper-logs"), storage(false).logDirectory());
        Files.delete(data(false).resolve("spawnkeeper-logs").resolve(MARK));
        write(data(false).resolve("spawnkeeper-logs/server.properties"), "motd=A");
        assertThrows(IOException.class, () -> storage(false).logDirectory());
        assertEquals("file", Files.readString(data(false).resolve("logs")));
        assertEquals(List.of("server.properties"), names(data(false).resolve("spawnkeeper-logs")));
    }

    @Test
    void logCannotReplaceMark() {
        assertTrue(LogFileName.parse(MARK).isEmpty());
    }

    /**
     * Without any other data, for example because the previous start could not delete them.
     */
    @Test
    void deletesOldFilesWithFolder() throws Exception {
        for (String name : List.of("spawnkeeper.0.log", "spawnkeeper.1.log", "spawnkeeper.19.log",
                "spawnkeeper.0.log.lck")) {
            write(old().resolve(name), "log");
        }
        assertEquals(List.of(), start(false));
        assertFalse(Files.exists(old()));
    }

    @Test
    void deletesOldFilesOfPortableVersion() throws Exception {
        write(data(true).resolve("servers.json"), "[]");
        write(data(true).resolve("spawnkeeper.0.log"), "log");
        write(data(true).resolve("spawnkeeper.1.log"), "log");
        write(data(true).resolve("spawnkeeper.20.log"), "user");
        write(old().resolve("spawnkeeper.0.log"), "of the installed version");
        assertEquals(List.of(), start(true));
        assertEquals(List.of("servers.json", "spawnkeeper.20.log", "spawnkeeper.lock"), names(data(true)));
        assertEquals(List.of("spawnkeeper.0.log"), names(old()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsEverythingElse(boolean portable) throws Exception {
        Path folder = portable ? data(true) : old();
        List<String> files = List.of(
                "latest.log", "spawnkeeper-0.log", "spawnkeeper.0.log.txt", "spawnkeeper.00.log", "spawnkeeper.20.log",
                "spawnkeeper.log", "spawnkeeper.x.log"
        );
        for (String file : files) {
            write(folder.resolve(file), "user");
        }
        write(folder.resolve("spawnkeeper.0.log/file"), "user");
        write(folder.resolve("spawnkeeper.1.log"), "log");
        assertEquals(List.of(), start(portable));
        for (String file : files) {
            assertEquals("user", Files.readString(folder.resolve(file)), file);
        }
        assertEquals("user", Files.readString(folder.resolve("spawnkeeper.0.log/file")));
        assertFalse(Files.exists(folder.resolve("spawnkeeper.1.log")));
    }

    @Test
    void keepsLinkedFile() throws Exception {
        Path target = home.resolve("target.log");
        write(target, "user");
        Files.createDirectories(old());
        link(old().resolve("spawnkeeper.0.log"), target);
        assertEquals(List.of(), start(false));
        assertTrue(Files.isSymbolicLink(old().resolve("spawnkeeper.0.log")));
        assertEquals("user", Files.readString(target));
    }

    @Test
    void deletesEmptyFolder() throws Exception {
        Files.createDirectories(old());
        assertEquals(List.of(), start(false));
        assertFalse(Files.exists(old()));
    }

    /**
     * Deleting a link works even if the folder behind it is not empty.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsLinkInPlaceOfOldFolder(boolean toData) throws Exception {
        Path target = toData ? data(false) : home.resolve("other drive");
        write(target.resolve("servers.json"), "[]");
        write(target.resolve("spawnkeeper.0.log"), "log");
        write(target.resolve("user.txt"), "user");
        link(old(), target);
        assertEquals(List.of(), start(false));
        assertTrue(Files.isSymbolicLink(old()));
        assertEquals("user", Files.readString(target.resolve("user.txt")));
        assertFalse(Files.exists(target.resolve("spawnkeeper.0.log")));
        assertEquals("[]", Files.readString(data(false).resolve("servers.json")));
    }

    @Test
    void startsIfOldFilesCannotBeDeleted() throws Exception {
        write(old().resolve("spawnkeeper.0.log"), "log");
        assumeTrue(old().toFile().setWritable(false) && !Files.isWritable(old()), "Needs file permissions");
        try {
            assertEquals(1, start(false).size());
        } finally {
            assertTrue(old().toFile().setWritable(true));
        }
        assertEquals(List.of("spawnkeeper.0.log"), names(old()));
        assertEquals(List.of(), start(false));
        assertFalse(Files.exists(old()));
    }

    private AppStorage storage(boolean portable) {
        return portable ? AppStorage.portable(home.resolve("portable")) : AppStorage.inHome(home);
    }

    private Path data(boolean portable) {
        return home.resolve(portable ? "portable/data" : "Spawnkeeper");
    }

    private Path old() {
        return home.resolve(".spawnkeeper");
    }

    private List<String> start(boolean portable) throws UserException {
        AppStorage storage = storage(portable);
        storage.checkWritable();
        storage.lock();
        try {
            return storage.moveFiles();
        } finally {
            storage.unlock();
        }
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

    private static List<String> names(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
