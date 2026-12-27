package io.github.justedlev.spawnkeeper.mods.local;

import io.github.justedlev.spawnkeeper.UserException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static io.github.justedlev.spawnkeeper.mods.local.TestMods.fabric;
import static io.github.justedlev.spawnkeeper.mods.local.TestMods.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModCopyTest {

    @TempDir
    Path directory;
    private Path client;
    private Path serverMods;
    private Path serverDirectory;

    @BeforeEach
    void setUp() throws Exception {
        client = directory.resolve("client/mods");
        serverDirectory = Files.createDirectories(directory.resolve("server"));
        serverMods = serverDirectory.resolve("mods");
    }

    @Test
    void copiesModsAndKeepsClient() throws Exception {
        List<ModFile> mods = List.of(mod("a"), mod("b"));
        Map<String, String> before = content(client);
        write(directory.resolve("server/mods/.spawnkeeper-0.part"), "left by a power failure");

        ModCopy.Result result = ModCopy.copy(serverDirectory, mods);
        assertEquals(mods, result.copied());
        assertEquals(before, content(serverMods));
        assertEquals(before, content(client));
    }

    @Test
    void neverReplacesServerMods() throws Exception {
        List<ModFile> mods = List.of(mod("a"), mod("b"), mod("c"));
        // The same file name, and the same mod in another file.
        write(serverMods.resolve("a.jar"), "something else");
        fabric(serverMods, "b-old.jar", "b", "0.1", "");

        ModCopy.Result result = ModCopy.copy(serverDirectory, mods);
        assertEquals(List.of("c.jar"), result.copied().stream().map(ModFile::fileName).toList());
        assertEquals(List.of("a.jar", "b.jar"), result.skipped().stream().map(ModFile::fileName).toList());
        assertEquals("something else", Files.readString(serverMods.resolve("a.jar")));
        assertEquals(List.of("a.jar", "b-old.jar", "c.jar"), List.copyOf(content(serverMods).keySet()));
    }

    @Test
    void leavesNothingAfterFailure() throws Exception {
        List<ModFile> mods = List.of(mod("a"), mod("b"));
        Files.delete(client.resolve("b.jar"));
        assertEquals(
                "error.mods.gone",
                assertThrows(UserException.class, () -> ModCopy.copy(serverDirectory, mods)).key()
        );
        assertFalse(Files.exists(serverMods));
    }

    @Test
    void removesFinishedFilesAfterFailure() throws Exception {
        List<ModFile> mods = List.of(mod("a"), mod("b"));
        write(serverMods.resolve("b.jar"), "added meanwhile");
        assertEquals(
                "error.mods.exists",
                assertThrows(UserException.class, () -> ModCopy.copyAll(serverMods, mods)).key()
        );
        assertEquals(Map.of("b.jar", "added meanwhile"), content(serverMods));

        // A folder cannot be read as a file.
        Files.delete(client.resolve("b.jar"));
        Files.createDirectory(client.resolve("b.jar"));
        Files.delete(serverMods.resolve("b.jar"));
        assertThrows(IOException.class, () -> ModCopy.copyAll(serverMods, mods));
        assertEquals(Map.of(), content(serverMods));
    }

    private ModFile mod(String id) throws IOException {
        return ModReader.read(fabric(client, id, "\"environment\": \"*\""), Loader.FABRIC);
    }

    private static Map<String, String> content(Path folder) throws IOException {
        Map<String, String> content = new TreeMap<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) {
                content.put(file.getFileName().toString(), Files.readString(file, StandardCharsets.ISO_8859_1));
            }
        }
        return content;
    }
}
