package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.server.LaunchCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class OldDataTest {

    private static final String LOCKED = "locked";
    private static final String CURRENT = OS.WINDOWS.isCurrentOs()
            ? "AppData/Local/Spawnhelm/"
            : ".config/spawnhelm/";

    @TempDir
    Path home;

    @ParameterizedTest
    @ValueSource(strings = {".spawnhelm", ".spawnkeeper"})
    void movesData(String old) throws Exception {
        write(old + "/servers.json", "[]");
        write(old + "/settings.json", "{}");
        write(old + "/backups.json", "{ }");
        assertEquals(List.of(), move());
        assertEquals(
                Map.of(
                        CURRENT + "servers.json",
                        "[]",
                        CURRENT + "settings.json",
                        "{}",
                        CURRENT + "backups.json",
                        "{ }"
                ),
                content()
        );
        assertFalse(Files.exists(home.resolve(old)));
        assertUnchanged();
    }

    @Test
    void doesNothingWithoutOldData() throws Exception {
        assertEquals(List.of(), move());
        assertEquals(Map.of(), content());
    }

    @Test
    void portableVersionTakesNothing() throws Exception {
        write(".spawnhelm/servers.json", "[]");
        assertEquals(List.of(), AppStorage.portable(home).moveOldData());
        assertEquals(Map.of(".spawnhelm/servers.json", "[]"), content());
    }

    @Test
    void keepsOtherFilesInOldFolder() throws Exception {
        write(".spawnhelm/servers.json", "[]");
        write(".spawnhelm/spawnhelm.0.log", "old");
        write(".spawnhelm/spawnhelm.lock", "");
        write(".spawnhelm/server/world/level.dat", "world");
        move();
        assertEquals(
                Map.of(
                        CURRENT + "servers.json",
                        "[]",
                        ".spawnhelm/spawnhelm.0.log",
                        "old",
                        ".spawnhelm/server/world/level.dat",
                        "world"
                ),
                content()
        );
    }

    /**
     * Fails at each step in turn, once before and once after the file has its new name. Afterwards, nothing is missing.
     */
    @ParameterizedTest
    @CsvSource({"0, false", "1, false", "2, false", "3, false", "0, true", "1, true", "2, true", "3, true"})
    void continuesAfterInterruption(int step, boolean replaced) throws Exception {
        Map<String, String> data = Map.of(
                "settings.json",
                "{}",
                "spawnhelm.properties",
                "console.lines=300",
                "backups.json",
                "{ }",
                "servers.json",
                "[]"
        );
        for (var file : data.entrySet()) {
            write(".spawnhelm/" + file.getKey(), file.getValue());
        }
        int[] calls = new int[1];
        SafeFiles.Replacement interrupted = (temporary, target) -> {
            boolean fails = calls[0]++ == step;
            if (!fails || replaced) {
                SafeFiles.ATOMIC.replace(temporary, target);
            }
            if (fails) {
                throw new IOException("interrupted");
            }
        };
        assertEquals(
                "error.data.move",
                assertThrows(UserException.class, () -> new OldData(home, current(), interrupted).move()).key()
        );
        Map<String, String> after = content();
        for (var file : data.entrySet()) {
            assertTrue(
                    file.getValue().equals(after.get(".spawnhelm/" + file.getKey()))
                            || file.getValue().equals(after.get(CURRENT + file.getKey())),
                    file.getKey()
            );
        }
        assertTrue(after.containsKey(".spawnhelm/servers.json"));

        assertEquals(List.of(), move());
        Map<String, String> expected = new TreeMap<>();
        data.forEach((name, text) -> expected.put(CURRENT + name, text));
        assertEquals(expected, content());
    }

    @Test
    void damagedCopyKeepsOriginal() throws Exception {
        write(".spawnhelm/servers.json", "[]");
        SafeFiles.Replacement damaging = (temporary, target) -> {
            Files.writeString(temporary, "[");
            SafeFiles.ATOMIC.replace(temporary, target);
        };
        assertThrows(UserException.class, () -> new OldData(home, current(), damaging).move());
        assertEquals(Map.of(".spawnhelm/servers.json", "[]"), content());
        move();
        assertEquals(Map.of(CURRENT + "servers.json", "[]"), content());
    }

    @Test
    void refusesToChooseBetweenLists() throws Exception {
        write(".spawnhelm/settings.json", "{}");
        write(".spawnhelm/servers.json", "[]");
        write(CURRENT + "servers.json", "[ ]");
        Map<String, String> before = content();
        assertRefused("error.data.twice");
        assertEquals(before, content());
    }

    @Test
    void refusesToChooseBetweenBackupsWithoutCurrentList() throws Exception {
        write(".spawnhelm/backups.json", "{}");
        write(".spawnhelm/servers.json", "[]");
        write(CURRENT + "backups.json", "{ }");
        Map<String, String> before = content();
        assertRefused("error.data.twice");
        assertEquals(before, content());
    }

    @Test
    void keepsCurrentSettings() throws Exception {
        write(".spawnhelm/settings.json", "{}");
        write(".spawnhelm/backups.json", "{}");
        write(CURRENT + "settings.json", "{ }");
        write(CURRENT + "backups.json", "{ }");
        write(CURRENT + "servers.json", "[]");
        Map<String, String> before = content();
        assertEquals(2, move().size());
        assertEquals(before, content());
    }

    /**
     * Version 1.2.1 did not use this list either, so it must not stop the update.
     */
    @Test
    void ignoresListOfSpawnkeeperIfThereIsNewerOne() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(".spawnhelm/servers.json", "[ ]");
        assertEquals(1, move().size());
        assertEquals(Map.of(".spawnkeeper/servers.json", "[]", CURRENT + "servers.json", "[ ]"), content());
    }

    @Test
    void findsListOfSpawnkeeperBehindNewerSettings() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(".spawnhelm/settings.json", "{}");
        assertEquals(List.of(), move());
        assertEquals(Map.of(CURRENT + "servers.json", "[]", CURRENT + "settings.json", "{}"), content());
    }

    @Test
    void finishesInterruptedMoveOfSpawnkeeper() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(CURRENT + "servers.json", "[]");
        assertEquals(List.of(), move());
        assertEquals(Map.of(CURRENT + "servers.json", "[]"), content());
    }

    @ParameterizedTest
    @CsvSource({
            ".spawnkeeper, spawnkeeper.lock, error.data.old-open", ".spawnhelm, spawnhelm.lock, error.already-open"
    })
    void waitsForOldVersion(String folder, String lock, String key) throws Exception {
        write(folder + "/servers.json", "[]");
        write(folder + "/" + lock, "");
        Process old = new ProcessBuilder(
                LaunchCommand.defaultJava(),
                "-cp",
                System.getProperty("java.class.path"),
                OldVersion.class.getName(),
                home.resolve(folder).resolve(lock).toString()
        )
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try {
            assertEquals(LOCKED, new BufferedReader(new InputStreamReader(old.getInputStream())).readLine());
            assertRefused(key);
            assertFalse(Files.exists(current().resolve("servers.json")));
            assertTrue(Files.exists(home.resolve(folder).resolve("servers.json")));
        } finally {
            old.destroyForcibly().waitFor();
        }
        move();
        assertEquals(Map.of(CURRENT + "servers.json", "[]"), content());
    }

    @ParameterizedTest
    @ValueSource(strings = {".spawnhelm", ".spawnkeeper"})
    void renamesConfiguration(String old) throws Exception {
        write(old + "/spawnkeeper.properties", "console.lines=300");
        move();
        assertEquals(Map.of(CURRENT + "spawnhelm.properties", "console.lines=300"), content());
    }

    @Test
    void prefersNewNameOfConfiguration() throws Exception {
        write(".spawnhelm/spawnkeeper.properties", "console.lines=300");
        write(".spawnhelm/spawnhelm.properties", "console.lines=400");
        assertEquals(1, move().size());
        assertEquals(
                Map.of(
                        ".spawnhelm/spawnkeeper.properties",
                        "console.lines=300",
                        CURRENT + "spawnhelm.properties",
                        "console.lines=400"
                ),
                content()
        );
    }

    @Test
    void unreadableListStopsStart() throws Exception {
        // A folder instead of a file cannot be read on any system.
        write(".spawnhelm/servers.json/file", "");
        assertRefused("error.data.move");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void oldFolderThatCannotBeChangedStopsStart() throws Exception {
        write(".spawnhelm/servers.json", "[]");
        write(".spawnhelm/spawnhelm.lock", "");
        Set<PosixFilePermission> before = protect(home.resolve(".spawnhelm"));
        try {
            assertRefused("error.data.move");
            assertRefused("error.data.move");
        } finally {
            Files.setPosixFilePermissions(home.resolve(".spawnhelm"), before);
        }
        move();
        assertEquals(Map.of(CURRENT + "servers.json", "[]"), content());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void newFolderThatCannotBeChangedStopsStart() throws Exception {
        write(".spawnhelm/servers.json", "[]");
        Files.createDirectories(current());
        Set<PosixFilePermission> before = protect(current());
        try {
            assertRefused("error.data.move");
        } finally {
            Files.setPosixFilePermissions(current(), before);
        }
        assertEquals(Map.of(".spawnhelm/servers.json", "[]"), content());
    }

    /**
     * Creating links needs special rights on Windows.
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void linkToCurrentFolderLosesNothing() throws Exception {
        write(CURRENT + "servers.json", "[]");
        Files.createSymbolicLink(home.resolve(".spawnhelm"), current());
        assertUnchanged();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void linkToOldFileLosesNothing() throws Exception {
        write(".spawnhelm/servers.json", "[]");
        Files.createDirectories(current());
        Files.createSymbolicLink(current().resolve("servers.json"), home.resolve(".spawnhelm/servers.json"));
        assertUnchanged();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void keepsLinkToOldFolder() throws Exception {
        write("drive/servers.json", "[]");
        Files.createSymbolicLink(home.resolve(".spawnhelm"), home.resolve("drive"));
        move();
        assertEquals(Map.of(CURRENT + "servers.json", "[]"), content());
        assertTrue(Files.isSymbolicLink(home.resolve(".spawnhelm")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void missingDriveIsNoEmptyList() throws Exception {
        Files.createSymbolicLink(home.resolve(".spawnhelm"), home.resolve("not-connected"));
        assertRefused("error.data.move");
        Files.delete(home.resolve(".spawnhelm"));
        Files.createDirectories(current());
        Files.createSymbolicLink(current().resolve("servers.json"), home.resolve("not-connected/servers.json"));
        assertThrows(IOException.class, AppStorage.inHome(home)::loadServers);
    }

    @Test
    void renamesConfigurationOfPortableVersion() throws Exception {
        write("data/spawnkeeper.properties", "console.lines=300");
        write(".spawnkeeper/servers.json", "[]");
        AppStorage.portable(home).renameConfiguration();
        assertEquals(
                Map.of("data/spawnhelm.properties", "console.lines=300", ".spawnkeeper/servers.json", "[]"),
                content()
        );
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void namesFileThatCannotBeRenamed() throws Exception {
        write("data/spawnkeeper.properties", "console.lines=300");
        AppStorage portable = AppStorage.portable(home);
        Set<PosixFilePermission> before = protect(home.resolve("data"));
        try {
            assertEquals(
                    "error.data.move-file",
                    assertThrows(UserException.class, portable::renameConfiguration).key()
            );
        } finally {
            Files.setPosixFilePermissions(home.resolve("data"), before);
        }
        portable.renameConfiguration();
        assertEquals(Map.of("data/spawnhelm.properties", "console.lines=300"), content());
    }

    /**
     * Makes a folder read-only and returns its previous permissions.
     */
    private static Set<PosixFilePermission> protect(Path folder) throws IOException {
        Set<PosixFilePermission> before = Files.getPosixFilePermissions(folder);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"));
        return before;
    }

    private Path current() {
        return home.resolve(CURRENT);
    }

    private List<String> move() throws UserException {
        return AppStorage.inHome(home).moveOldData();
    }

    private void assertRefused(String key) {
        assertEquals(key, assertThrows(UserException.class, this::move).key());
    }

    private void assertUnchanged() throws Exception {
        Map<String, String> before = content();
        move();
        assertEquals(before, content());
    }

    private void write(String path, String content) throws IOException {
        Path file = home.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /**
     * Returns the text of all files except the locks by their path.
     */
    private Map<String, String> content() throws IOException {
        Map<String, String> content = new TreeMap<>();
        try (Stream<Path> files = Files.walk(home)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(file -> !file.toString().endsWith(".lock")).toList()) {
                content.put(home.relativize(file).toString().replace('\\', '/'), Files.readString(file));
            }
        }
        return content;
    }

    /**
     * Holds the lock of an old version until it is killed.
     */
    static final class OldVersion {

        public static void main(String[] args) throws Exception {
            FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE);
            System.out.println(channel.tryLock() == null ? "refused" : LOCKED);
            // Ends with the test process if that is killed first.
            System.in.read();
            channel.close();
        }
    }
}
