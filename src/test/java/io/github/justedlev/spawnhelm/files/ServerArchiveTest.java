package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.ServerArchive.Parts;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.opentest4j.TestAbortedException;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class ServerArchiveTest {

    private static final Parts NOTHING_ELSE = new Parts(false, false);
    private static final TransferProgress IGNORED = share -> {
    };
    private static final String SETTINGS = """
            {"format": 1, "server": {"name": "First", "jarName": "server.jar", "minRamMb": 1024, "maxRamMb": 2048,
            "javaArguments": "", "serverArguments": ""}}""";

    @TempDir
    Path temporary;

    private Path server;
    private Path exports;
    private Path target;
    private Path imported;
    private ServerProfile profile;

    @BeforeEach
    void createServer() throws IOException {
        server = Files.createDirectory(temporary.resolve("private name"));
        exports = Files.createDirectory(temporary.resolve("exports"));
        target = exports.resolve("First.zip");
        imported = Files.createDirectory(temporary.resolve("imported"));
        write(server.resolve("server.jar"), "jar");
        write(server.resolve("server.properties"), "motd=Привет\n");
        write(server.resolve("world/region/r.0.0.mca"), "region");
        write(server.resolve("world/session.lock"), "");
        write(server.resolve("backups/world-1.zip"), "backup");
        write(server.resolve("logs/latest.log"), "log");
        write(server.resolve("plugins/logs/kept.txt"), "kept");
        Files.createDirectory(server.resolve("empty"));
        profile = new ServerProfile(
                "id",
                "First",
                server.toString(),
                "server.jar",
                1024,
                3000,
                temporary.resolve("java").toString(),
                "-Da=\"b c\"",
                "--port 1",
                true,
                true,
                true
        );
    }

    private void export(Parts parts) throws Exception {
        ServerArchive.write(profile, new BackupSchedule(6, 3), parts, target, IGNORED);
    }

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true", "true, true"})
    void importsWhatWasExported(boolean backups, boolean logs) throws Exception {
        FileTime time = FileTime.from(Instant.parse("2024-05-06T07:08:10Z"));
        Files.setLastModifiedTime(server.resolve("backups/world-1.zip"), time);
        export(new Parts(backups, logs));
        assertEquals(List.of(target), FileTree.children(exports));

        ServerArchive archive = ServerArchive.read(target);
        assertEquals(ServerArchive.Settings.of(profile, new BackupSchedule(6, 3)), archive.settings());
        archive.unpack(imported, IGNORED);

        Map<String, String> expected = contents(server);
        expected.remove("world/session.lock");
        expected.keySet().removeIf(name -> !backups && name.startsWith("backups"));
        expected.keySet().removeIf(name -> !logs && name.startsWith("logs"));
        assertEquals(expected, contents(imported));
        if (backups) {
            assertEquals(time, Files.getLastModifiedTime(imported.resolve("backups/world-1.zip")));
        }
    }

    @Test
    void importsArchiveOfSpawnkeeper() throws Exception {
        zip(Map.of("spawnkeeper-server.json", SETTINGS, "server/server.jar", "jar"));
        ServerArchive.read(target).unpack(imported, IGNORED);
        assertEquals("jar", Files.readString(imported.resolve("server.jar")));
    }

    @Test
    void leavesOutPathsOfThisComputer() throws Exception {
        export(NOTHING_ELSE);
        ServerArchive archive = ServerArchive.read(target);
        ServerProfile created = archive.settings().profile("Second", imported);
        assertEquals("", created.javaPath());
        assertEquals(imported, created.directoryPath());
        assertNotEquals(profile.id(), created.id());
        try (var zip = new ZipFile(target.toFile())) {
            String settings = new String(
                    zip.getInputStream(zip.getEntry(ServerArchive.SETTINGS)).readAllBytes(),
                    StandardCharsets.UTF_8
            );
            assertFalse(settings.contains("private name"), settings);
            assertFalse(settings.contains("java\""), settings);
        }
    }

    @Test
    void measuresWhatIsExported() throws Exception {
        long small = ServerArchive.measure(server, NOTHING_ELSE, IGNORED);
        assertEquals(small + 6, ServerArchive.measure(server, new Parts(true, false), IGNORED));
        assertEquals(small + 3, ServerArchive.measure(server, new Parts(false, true), IGNORED));
        assertEquals(small + 9, ServerArchive.measure(server, new Parts(true, true), IGNORED));
    }

    @Test
    void reportsProgress() throws Exception {
        double[] last = new double[1];
        TransferProgress growing = share -> {
            assertTrue(share >= last[0] && share <= 1, share + " after " + last[0]);
            last[0] = share;
        };
        ServerArchive.write(profile, BackupSchedule.OFF, NOTHING_ELSE, target, growing);
        assertEquals(1, last[0]);
        last[0] = 0;
        ServerArchive.read(target).unpack(imported, growing);
        assertEquals(1, last[0]);
    }

    @Test
    void canceledExportLeavesNothing() throws Exception {
        for (int calls : List.of(1, 5, 12, 20)) {
            assertThrows(
                    InterruptedIOException.class,
                    () -> ServerArchive.write(
                            profile,
                            BackupSchedule.OFF,
                            new Parts(true, true),
                            target,
                            cancelAfter(calls)
                    )
            );
            assertEquals(List.of(), FileTree.children(exports));
        }
        // The very last moment, when an existing file could already be lost.
        write(target, "previous");
        assertThrows(
                InterruptedIOException.class,
                () -> ServerArchive.write(
                        profile,
                        BackupSchedule.OFF,
                        NOTHING_ELSE,
                        target,
                        share -> {
                            if (share == 1) {
                                throw new InterruptedIOException();
                            }
                        }
                )
        );
        assertEquals("previous", Files.readString(target));
        assertEquals(List.of(target), FileTree.children(exports));
    }

    private static TransferProgress cancelAfter(int calls) {
        int[] count = new int[1];
        return share -> {
            if (++count[0] >= calls) {
                throw new InterruptedIOException();
            }
        };
    }

    @Test
    void refusesFileInFolderOfServer() throws Exception {
        for (Path inside : List.of(server.resolve("a.zip"), server.resolve("world/a.zip"))) {
            assertRefused(
                    "error.export.link-loop",
                    () -> ServerArchive.write(
                            profile,
                            BackupSchedule.OFF,
                            NOTHING_ELSE,
                            inside,
                            IGNORED
                    )
            );
            assertFalse(Files.exists(inside));
        }
        // This folder is not exported.
        target = server.resolve("backups/a.zip");
        export(NOTHING_ELSE);
        ServerArchive.read(target).unpack(imported, IGNORED);
        assertFalse(Files.exists(imported.resolve("backups")));
    }

    @Test
    void refusesServerThatCannotBeImported() throws Exception {
        Files.delete(server.resolve("server.jar"));
        assertRefused("error.jar.missing", () -> export(NOTHING_ELSE));
        FileTree.delete(server, new ArrayList<>());
        assertRefused("error.folder.missing", () -> export(NOTHING_ELSE));
        assertEquals(List.of(), FileTree.children(exports));
    }

    @Test
    void exportsFilesBehindLinks() throws Exception {
        write(temporary.resolve("disk/r.mca"), "linked");
        link(server.resolve("linked"), temporary.resolve("disk"));
        export(NOTHING_ELSE);
        ServerArchive.read(target).unpack(imported, IGNORED);
        assertFalse(Files.isSymbolicLink(imported.resolve("linked")));
        assertEquals("linked", Files.readString(imported.resolve("linked/r.mca")));
    }

    @Test
    void refusesBrokenAndEndlessLinks() throws Exception {
        link(server.resolve("backups/broken"), temporary.resolve("missing"));
        // A folder that is left out does not matter.
        export(NOTHING_ELSE);
        Files.delete(target);
        assertRefused("error.export.link-broken", () -> export(new Parts(true, false)));
        link(server.resolve("around"), server);
        assertRefused("error.export.link-loop", () -> export(NOTHING_ELSE));
        assertRefused(
                "error.export.link-loop",
                () -> ServerArchive.measure(server, NOTHING_ELSE, IGNORED)
        );
        assertEquals(List.of(), FileTree.children(exports));
    }

    @Test
    void refusesOtherFiles() throws Exception {
        write(target, "no archive");
        assertRefused("error.import.unknown", () -> ServerArchive.read(target));
        zip(Map.of("world/level.dat", "x"));
        assertRefused("error.import.unknown", () -> ServerArchive.read(target));
        zip(Map.of(ServerArchive.SETTINGS, "{}"));
        assertRefused("error.import.unknown", () -> ServerArchive.read(target));
        assertThrows(IOException.class, () -> ServerArchive.read(exports.resolve("missing.zip")));
    }

    /**
     * Everything except the number can be different in a later format.
     */
    @Test
    void refusesNewerFormat() throws Exception {
        zip(Map.of(ServerArchive.SETTINGS, "{\"format\": 2, \"server\": [\"unknown\"]}"));
        assertRefused("error.import.newer", () -> ServerArchive.read(target));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"{", "{\"format\": 1}", "{\"format\": 1, \"server\": 5}",
                    "{\"format\": 1, \"server\": {\"name\": \"First\"}}",
                    "{\"format\": 1, \"server\": {\"jarName\": \"../other.jar\"}}",
                    "{\"format\": 1, \"server\": {\"jarName\": \"C:\\\\other.jar\"}}",
                    "{\"format\": 1, \"server\": {\"jarName\": \"..\"}}"}
    )
    void refusesDamagedSettings(String settings) throws Exception {
        zip(Map.of(ServerArchive.SETTINGS, settings));
        assertRefused("error.import.damaged", () -> ServerArchive.read(target));
    }

    @Test
    void refusesUnusableArguments() throws Exception {
        zip(Map.of(
                ServerArchive.SETTINGS,
                SETTINGS.replace("\"javaArguments\": \"\"", "\"javaArguments\": \"-Xmx90G\"")
        ));
        assertRefused("error.arguments.memory", () -> ServerArchive.read(target));
        zip(Map.of(
                ServerArchive.SETTINGS,
                SETTINGS.replace("\"serverArguments\": \"\"", "\"serverArguments\": \"a\\nb\"")
        ));
        assertRefused("error.arguments.control", () -> ServerArchive.read(target));
    }

    @Test
    void refusesIncompleteArchive() throws Exception {
        export(NOTHING_ELSE);
        byte[] complete = Files.readAllBytes(target);
        Files.write(target, Arrays.copyOf(complete, complete.length - 30));
        assertRefused("error.import.damaged", () -> ServerArchive.read(target));
        int settings = indexOf(complete, ServerArchive.SETTINGS, 0) + ServerArchive.SETTINGS.length();
        Files.write(target, Arrays.copyOf(complete, settings + 10));
        assertRefused("error.import.damaged", () -> ServerArchive.read(target));
        // Without the name of the settings, nothing shows what the file was.
        Files.write(target, Arrays.copyOf(complete, 20));
        assertRefused("error.import.unknown", () -> ServerArchive.read(target));
    }

    @Test
    void refusesDamagedContent() throws Exception {
        byte[] random = new byte[10_000];
        new Random(1).nextBytes(random);
        Files.write(server.resolve("server.jar"), random);
        export(NOTHING_ELSE);
        byte[] archive = Files.readAllBytes(target);
        // Random bytes are stored almost unchanged, so this is inside of the file.
        int position = indexOf(archive, "server/server.jar", 0) + 5000;
        archive[position] ^= 1;
        Files.write(target, archive);
        assertRefused("error.import.damaged", () -> ServerArchive.read(target).unpack(imported, IGNORED));
    }

    @Test
    void refusesArchiveWhoseEntriesEndEarly() throws Exception {
        export(NOTHING_ELSE);
        byte[] archive = Files.readAllBytes(target);
        // The signature of the entry, 30 bytes before its name.
        archive[indexOf(archive, "server/world/", 0) - 30] = 0;
        Files.write(target, archive);
        assertRefused("error.import.damaged", () -> ServerArchive.read(target).unpack(imported, IGNORED));
    }

    @Test
    void refusesArchiveWithoutServerFile() throws Exception {
        zip(Map.of(ServerArchive.SETTINGS, SETTINGS, "server/other.jar", "jar"));
        assertRefused("error.import.damaged", () -> ServerArchive.read(target).unpack(imported, IGNORED));
        zip(Map.of(ServerArchive.SETTINGS, SETTINGS, "server/server.jar/", ""));
        assertRefused("error.import.damaged", () -> ServerArchive.read(target).unpack(imported, IGNORED));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"server/../evil.txt", "server/../../evil.txt", "server/a/../../evil.txt", "../evil.txt",
                    "evil.txt", "server", "/evil.txt", "server/../imported-evil/evil.txt"}
    )
    void refusesPathsOutOfTheFolder(String name) throws Exception {
        assertUnsafe(name);
    }

    @Test
    void refusesAbsolutePaths() throws Exception {
        assertUnsafe("server/" + temporary.resolve("evil.txt").toAbsolutePath());
    }

    private void assertUnsafe(String name) throws Exception {
        Set<String> before = contents(temporary).keySet();
        zip(orderedMap(
                ServerArchive.SETTINGS,
                SETTINGS,
                "server/server.jar",
                "jar",
                name,
                "evil"
        ));
        assertRefused("error.import.unsafe", () -> ServerArchive.read(target).unpack(imported, IGNORED));
        Set<String> after = contents(temporary).keySet();
        after.removeAll(before);
        after.removeAll(Set.of("exports/First.zip", "imported/server.jar"));
        assertEquals(Set.of(), after);
    }

    /**
     * Other programs would create a link here, and then write through it.
     */
    @Test
    void neverCreatesLinks() throws Exception {
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        zip(orderedMap(
                ServerArchive.SETTINGS,
                SETTINGS,
                "server/server.jar",
                "jar",
                "server/link",
                outside.toString()
        ));
        markAsLink("server/link");
        ServerArchive.read(target).unpack(imported, IGNORED);
        assertTrue(Files.isRegularFile(imported.resolve("link"), LinkOption.NOFOLLOW_LINKS));

        zip(orderedMap(
                ServerArchive.SETTINGS,
                SETTINGS,
                "server/server.jar",
                "jar",
                "server/link",
                outside.toString(),
                "server/link/evil.txt",
                "evil"
        ));
        markAsLink("server/link");
        Path second = Files.createDirectory(temporary.resolve("second"));
        assertThrows(IOException.class, () -> ServerArchive.read(target).unpack(second, IGNORED));
        assertEquals(List.of(), FileTree.children(outside));
    }

    /**
     * Sets the file type of Unix in the list at the end of the archive, as zip programs on Linux do.
     */
    private void markAsLink(String name) throws IOException {
        byte[] archive = Files.readAllBytes(target);
        int header = centralHeader(archive, name);
        archive[header + 5] = 3;
        ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN).putInt(header + 38, 0120777 << 16);
        Files.write(target, archive);
    }

    @Test
    void refusesMoreThanFitsOnTheDisk() throws Exception {
        write(server.resolve("large.txt"), "a".repeat(3 * 1024 * 1024));
        export(NOTHING_ELSE);
        long free = ServerArchive.FREE_RESERVE + 2 * 1024 * 1024;
        ServerArchive honest = ServerArchive.read(target);
        assertTrue(honest.size() > 3 * 1024 * 1024);
        assertEquals(
                258L,
                assertRefused("error.import.space", () -> honest.unpack(imported, free, IGNORED))
                        .arguments()[0]
        );
        assertEquals(List.of(), FileTree.children(imported));

        // The archive now says that the file has a single byte.
        byte[] archive = Files.readAllBytes(target);
        ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(centralHeader(archive, "server/large.txt") + 24, 1);
        Files.write(target, archive);
        ServerArchive lying = ServerArchive.read(target);
        assertTrue(lying.size() < 1024 * 1024);
        assertRefused("error.import.space", () -> lying.unpack(imported, free, IGNORED));
        assertTrue(FileTree.size(imported) <= 2 * 1024 * 1024);
    }

    @Test
    void refusesTooManyEmptyFiles() throws Exception {
        Map<String, String> files = orderedMap(ServerArchive.SETTINGS, SETTINGS, "server/server.jar", "jar");
        for (int i = 0; i < 300; i++) {
            files.put("server/" + i, "");
        }
        zip(files);
        assertRefused(
                "error.import.space",
                () -> ServerArchive.read(target)
                        .unpack(imported, ServerArchive.FREE_RESERVE + 1024 * 1024, IGNORED)
        );
    }

    @Test
    void fitsMemoryToTheComputer() throws Exception {
        export(NOTHING_ELSE);
        ServerArchive.Settings settings = ServerArchive.read(target).settings();
        assertMemory(1024, 3000, settings.withMemoryUpTo(3000));
        assertMemory(1024, 1536, settings.withMemoryUpTo(1536));
        assertMemory(600, 600, settings.withMemoryUpTo(600));
        assertMemory(512, 512, settings.withMemoryUpTo(-5));
        zip(Map.of(ServerArchive.SETTINGS, SETTINGS.replace("1024", "-1").replace("2048", "-7")));
        assertMemory(512, 512, ServerArchive.read(target).settings().withMemoryUpTo(4096));
    }

    private static void assertMemory(int min, int max, ServerArchive.Settings settings) {
        assertArrayEquals(new int[]{min, max}, new int[]{settings.minRamMb(), settings.maxRamMb()});
    }

    private interface Action {
        void run() throws Exception;
    }

    private static UserException assertRefused(String key, Action action) {
        UserException error = assertThrows(UserException.class, action::run);
        assertEquals(key, error.key());
        return error;
    }

    private static Map<String, String> orderedMap(String... namesAndContents) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < namesAndContents.length; i += 2) {
            map.put(namesAndContents[i], namesAndContents[i + 1]);
        }
        return map;
    }

    /**
     * The settings always come first.
     */
    private void zip(Map<String, String> files) throws IOException {
        List<String> names = files.keySet().stream()
                .sorted((a, b) -> Boolean.compare(b.endsWith("-server.json"), a.endsWith("-server.json")))
                .toList();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(files.get(name).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    /**
     * Returns where the entry begins in the list at the end of the archive.
     */
    private static int centralHeader(byte[] archive, String name) {
        int first = indexOf(archive, new String(new byte[]{'P', 'K', 1, 2}, StandardCharsets.ISO_8859_1), 0);
        return indexOf(archive, name, first) - 46;
    }

    private static int indexOf(byte[] archive, String text, int from) {
        int index = new String(archive, StandardCharsets.ISO_8859_1).indexOf(text, from);
        assertTrue(index >= 0, text);
        return index;
    }

    /**
     * Returns the files by their relative path, and folders with a slash at the end.
     */
    private static Map<String, String> contents(Path folder) throws IOException {
        try (Stream<Path> files = Files.walk(folder)) {
            Map<String, String> contents = new LinkedHashMap<>();
            for (Path file : files.toList()) {
                String name = folder.relativize(file).toString().replace(File.separatorChar, '/');
                if (Files.isDirectory(file)) {
                    contents.put(name + "/", "");
                } else {
                    contents.put(name, Files.readString(file, StandardCharsets.ISO_8859_1));
                }
            }
            return contents;
        }
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static void link(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (FileSystemException e) {
            // Windows only allows this for administrators and in developer mode.
            if (System.getProperty("os.name").startsWith("Windows")) {
                throw new TestAbortedException("Links cannot be created here", e);
            }
            throw e;
        }
    }
}
