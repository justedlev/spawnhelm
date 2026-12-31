package io.github.justedlev.spawnhelm.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogDirectoryTest {

    @TempDir
    Path home;

    @Test
    void usesOwnFolderOfEachVersion() throws Exception {
        Path installed = AppStorage.inHome(home).prepareLogDirectory();
        String expected = OS.WINDOWS.isCurrentOs() ? "AppData/Local/Spawnhelm/logs" : ".local/state/spawnhelm/logs";
        assertEquals(home.resolve(expected), installed);
        assertTrue(Files.isDirectory(installed));
        assertEquals(home.resolve("data/logs"), AppStorage.portable(home).prepareLogDirectory());
        assertTrue(Files.isDirectory(home.resolve("data/logs")));
    }

    @Test
    void usesFolderWithOtherFilesAndKeepsThem() throws Exception {
        Path world = Files.createDirectories(home.resolve("data/logs/world")).resolve("level.dat");
        Files.writeString(world, "world");
        Path logs = AppStorage.portable(home).prepareLogDirectory();
        assertEquals(home.resolve("data/logs"), logs);
        try (LogFile log = LogFile.start(logs)) {
            assertEquals("", log.read());
        }
        assertEquals("world", Files.readString(world));
    }

    /**
     * Creating links needs special rights on Windows.
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void neverFollowsLink() throws Exception {
        Path other = Files.createDirectory(home.resolve("other"));
        Files.createSymbolicLink(Files.createDirectory(home.resolve("data")).resolve("logs"), other);
        assertThrows(NotDirectoryException.class, () -> AppStorage.portable(home).prepareLogDirectory());
        assertEquals(0, other.toFile().list().length);
    }
}
