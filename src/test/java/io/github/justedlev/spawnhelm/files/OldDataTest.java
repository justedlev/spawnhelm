package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.server.LaunchCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class OldDataTest {

    private static final String LOCKED = "locked";

    @TempDir
    Path home;

    @Test
    void movesFolder() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(".spawnkeeper/settings.json", "{}");
        write(".spawnkeeper/backups.json", "{ }");
        write(".spawnkeeper/spawnkeeper.0.log", "old");
        move();
        assertEquals(
                Map.of(
                        ".spawnhelm/servers.json", "[]", ".spawnhelm/settings.json", "{}",
                        ".spawnhelm/backups.json", "{ }", ".spawnhelm/spawnkeeper.0.log", "old"
                ), content()
        );
        assertFalse(Files.exists(home.resolve(".spawnkeeper")));
    }

    @Test
    void doesNothingWithoutOldData() throws Exception {
        move();
        try (Stream<Path> files = Files.list(home)) {
            assertEquals(0, files.count());
        }
    }

    /**
     * The old version creates its folder again if the user starts it after the move.
     */
    @Test
    void keepsCurrentList() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(".spawnhelm/servers.json", "[ ]");
        assertUnchanged();
    }

    @Test
    void refusesToChooseBetweenFolders() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(".spawnhelm/settings.json", "{}");
        Map<String, String> before = content();
        assertRefused("error.data.twice");
        assertEquals(before, content());
    }

    @Test
    void usesNewFolderIfOldOneHasNoList() throws Exception {
        write(".spawnkeeper/settings.json", "{}");
        write(".spawnhelm/settings.json", "{ }");
        assertUnchanged();
    }

    @Test
    void waitsForOldVersion() throws Exception {
        write(".spawnkeeper/servers.json", "[]");
        write(".spawnkeeper/spawnkeeper.lock", "");
        Process old = new ProcessBuilder(
                LaunchCommand.defaultJava(), "-cp", System.getProperty("java.class.path"),
                OldVersion.class.getName(), home.resolve(".spawnkeeper/spawnkeeper.lock").toString()
        )
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try {
            assertEquals(LOCKED, new BufferedReader(new InputStreamReader(old.getInputStream())).readLine());
            assertRefused("error.data.old-open");
            assertFalse(Files.exists(home.resolve(".spawnhelm")));
        } finally {
            old.destroyForcibly().waitFor();
        }
        move();
        assertTrue(Files.exists(home.resolve(".spawnhelm/servers.json")));
    }

    @Test
    void renamesConfiguration() throws Exception {
        write(".spawnkeeper/spawnkeeper.properties", "console.lines=300");
        move();
        assertEquals(Map.of(".spawnhelm/spawnhelm.properties", "console.lines=300"), content());
    }

    @Test
    void finishesInterruptedMove() throws Exception {
        write(".spawnhelm/spawnkeeper.properties", "console.lines=300");
        move();
        assertEquals(Map.of(".spawnhelm/spawnhelm.properties", "console.lines=300"), content());
    }

    @Test
    void keepsNewConfiguration() throws Exception {
        write(".spawnhelm/spawnkeeper.properties", "console.lines=300");
        write(".spawnhelm/spawnhelm.properties", "console.lines=400");
        assertUnchanged();
    }

    @Test
    void renamesConfigurationOfPortableVersion() throws Exception {
        write("data/spawnkeeper.properties", "console.lines=300");
        write(".spawnkeeper/servers.json", "[]");
        AppStorage.portable(home).moveOldData();
        assertEquals(
                Map.of("data/spawnhelm.properties", "console.lines=300", ".spawnkeeper/servers.json", "[]"), content()
        );
    }

    private void move() throws UserException {
        AppStorage.inHome(home).moveOldData();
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
     * Returns the text of all files by their path.
     */
    private Map<String, String> content() throws IOException {
        Map<String, String> content = new TreeMap<>();
        try (Stream<Path> files = Files.walk(home)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                content.put(home.relativize(file).toString().replace('\\', '/'), Files.readString(file));
            }
        }
        return content;
    }

    /**
     * Holds the lock of Spawnkeeper until it is killed.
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
