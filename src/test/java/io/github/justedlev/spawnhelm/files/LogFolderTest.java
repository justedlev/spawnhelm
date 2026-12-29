package io.github.justedlev.spawnhelm.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogFolderTest {

    @TempDir
    Path home;

    @Test
    void usesOwnFolderOfEachVersion() throws Exception {
        assertEquals(home.resolve(".local/state/spawnhelm/logs"), AppStorage.installedLogDirectory(home, false));
        assertEquals(home.resolve("AppData/Local/Spawnhelm Logs"), AppStorage.installedLogDirectory(home, true));
        Path installed = AppStorage.inHome(home).prepareLogDirectory();
        assertEquals(AppStorage.installedLogDirectory(home, OS.WINDOWS.isCurrentOs()), installed);
        assertTrue(Files.isDirectory(installed));
        assertEquals(home.resolve("data/logs"), AppStorage.portable(home).prepareLogDirectory());
        assertTrue(Files.isDirectory(home.resolve("data/logs")));
    }

    @Test
    void keepsUsingFolderWithItsOwnFiles() throws Exception {
        Path logs = LogFolder.prepare(home.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"), "line");
        assertEquals(logs, LogFolder.prepare(home.resolve("logs")));
        assertEquals("line", Files.readString(logs.resolve("latest.log")));
    }

    @Test
    void usesEmptyFolder() throws Exception {
        Path logs = Files.createDirectory(home.resolve("logs"));
        assertEquals(logs, LogFolder.prepare(home.resolve("logs")));
    }

    /**
     * A server can be in this folder, or this can be the log folder of a server.
     */
    @Test
    void neverUsesFolderWithOtherFiles() throws Exception {
        Path world = Files.createDirectories(home.resolve("logs/world")).resolve("level.dat");
        Files.writeString(world, "world");
        Files.writeString(home.resolve("logs/latest.log"), "server");
        Files.writeString(home.resolve("logs/spawnhelm-2020-01-01-1.log.gz"), "old");
        Path logs = LogFolder.prepare(home.resolve("logs"));
        assertEquals(home.resolve("spawnhelm-logs"), logs);
        assertEquals(logs, LogFolder.prepare(home.resolve("logs")));
        try (LogFile log = LogFile.start(logs)) {
            assertEquals("", log.read());
        }
        assertEquals("world", Files.readString(world));
        assertEquals("server", Files.readString(home.resolve("logs/latest.log")));
        assertEquals("old", Files.readString(home.resolve("logs/spawnhelm-2020-01-01-1.log.gz")));
        assertFalse(Files.exists(home.resolve("logs").resolve(LogFolder.MARK)));
    }

    @Test
    void failsIfBothFoldersHaveOtherFiles() throws Exception {
        for (String name : new String[]{"logs", "spawnhelm-logs"}) {
            Files.writeString(Files.createDirectory(home.resolve(name)).resolve("file"), "");
        }
        IOException problem = assertThrows(
                DirectoryNotEmptyException.class, () -> LogFolder.prepare(home.resolve("logs"))
        );
        assertEquals(1, problem.getSuppressed().length);
    }

    /**
     * Creating links needs special rights on Windows.
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void neverFollowsLink() throws Exception {
        Path other = Files.createDirectory(home.resolve("other"));
        Files.createSymbolicLink(home.resolve("logs"), other);
        assertEquals(home.resolve("spawnhelm-logs"), LogFolder.prepare(home.resolve("logs")));
        assertEquals(0, other.toFile().list().length);
    }

    @Test
    void logFileCannotReplaceMark() {
        assertTrue(LogFileName.parse(LogFolder.MARK).isEmpty());
    }
}
