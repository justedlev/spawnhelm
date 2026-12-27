package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.LogFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpawnhelmApplicationTest {

    @TempDir
    Path home;

    @Test
    void logsStartProblemsAndEnd() throws Exception {
        AppStorage storage = AppStorage.inHome(home);
        Files.createDirectories(storage.logDirectory());
        Files.writeString(storage.configurationFile(), "logging.level=secret\n");
        try (LogFile log = new LogFile(storage.logDirectory())) {
            SpawnhelmApplication.startLog(storage);
            new SpawnhelmApplication().stop();
            List<String> lines = log.read().lines().toList();
            assertEquals(3, lines.size());
            assertTrue(
                    lines.get(0).contains("] i.g.j.s.SpawnhelmApplication             : Spawnhelm (development "
                            + "version) started, Java " + System.getProperty("java.version")), lines.get(0)
            );
            assertTrue(lines.get(1).contains(" WARN ") && lines.get(1).contains("logging.level must be"), lines.get(1));
            assertTrue(lines.get(2).endsWith(": Spawnhelm closes"), lines.get(2));
            assertFalse(log.read().contains("secret"));
        }
    }

    @Test
    void movesDataBeforeTheLogStarts() throws Exception {
        writeOldList();
        AppStorage storage = AppStorage.inHome(home);
        try (LogFile log = new LogFile(storage.logDirectory())) {
            assertEquals(Optional.empty(), SpawnhelmApplication.prepare(storage));
            assertEquals("[]", Files.readString(home.resolve(".spawnhelm/servers.json")));
            assertTrue(log.read().contains(" started, Java "), log.read());
        }
    }

    @Test
    void failedMoveCanBeRepeated() throws Exception {
        writeOldList();
        Path settings = Files.createDirectory(home.resolve(".spawnhelm")).resolve("settings.json");
        Files.writeString(settings, "{}");
        AppStorage storage = AppStorage.inHome(home);
        try (LogFile ignored = new LogFile(storage.logDirectory())) {
            assertEquals(
                    Optional.of("error.data.twice"), SpawnhelmApplication.prepare(storage).map(UserException::key)
            );
            try (Stream<Path> files = Files.list(home.resolve(".spawnhelm"))) {
                // Not even a log file, which would create the folder and stop the next move.
                assertEquals(List.of(settings), files.toList());
            }
            Files.delete(settings);
            Files.delete(settings.getParent());
            assertEquals(Optional.empty(), SpawnhelmApplication.prepare(storage));
            assertEquals("[]", Files.readString(home.resolve(".spawnhelm/servers.json")));
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void failedRenameCreatesNoNewFolder() throws Exception {
        writeOldList();
        AppStorage storage = AppStorage.inHome(home);
        Set<PosixFilePermission> before = Files.getPosixFilePermissions(home);
        try (LogFile ignored = new LogFile(storage.logDirectory())) {
            Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("r-xr-xr-x"));
            try {
                assertEquals(
                        Optional.of("error.data.move"), SpawnhelmApplication.prepare(storage).map(UserException::key)
                );
            } finally {
                Files.setPosixFilePermissions(home, before);
            }
            assertFalse(Files.exists(home.resolve(".spawnhelm")));
            assertEquals(Optional.empty(), SpawnhelmApplication.prepare(storage));
            assertEquals("[]", Files.readString(home.resolve(".spawnhelm/servers.json")));
        }
    }

    private void writeOldList() throws IOException {
        Files.writeString(Files.createDirectory(home.resolve(".spawnkeeper")).resolve("servers.json"), "[]");
    }
}
