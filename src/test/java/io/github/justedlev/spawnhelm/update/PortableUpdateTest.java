package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.LocalSystem;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replaces small versions that only contain texts. The launcher is imitated by {@link #startedVersion}, so each test
 * can check which version would start.
 */
@Timeout(60)
class PortableUpdateTest {

    private static final boolean WINDOWS = LocalSystem.isWindows();
    private static final String PREFIX = WINDOWS ? "" : "lib/";
    private static final TransferProgress IGNORED = share -> {
    };

    @TempDir
    Path temporary;

    private Path root;
    private InstalledCopy copy;
    private PortableFolder portable;
    /**
     * What belongs to the user, with its content.
     */
    private Map<String, String> own;

    @BeforeEach
    void setUp() throws IOException {
        root = temporary.resolve("My Spawnhelm");
        FakeArchive.version("1.0.0", WINDOWS).extract(root);
        for (String name : List.of(
                "data/servers.json",
                "servers/first/world/level.dat",
                "notes.txt",
                PREFIX + "app/mine.txt",
                PREFIX + "runtime/lib/mine.txt",
                "versions/mine.txt",
                "versions/My version/file.txt"
        )) {
            Path file = root.resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "mine: " + name);
        }
        own = files();
        own.values().removeIf(content -> !content.startsWith("mine: "));
        copy = new InstalledCopy(
                WINDOWS ? PackageType.PORTABLE_WINDOWS : PackageType.PORTABLE_LINUX,
                root.resolve(WINDOWS ? "Spawnhelm.exe" : "bin/Spawnhelm")
        );
        portable = new PortableFolder(copy);
        assertStarts("1.0.0");
    }

    private Map<String, String> files() throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(path).toString().replace('\\', '/'), Files.readString(path));
            }
        }
        return files;
    }

    /**
     * Reads the file of the launcher like jpackage's launcher, and checks that everything it names is there.
     */
    private String startedVersion() throws IOException {
        Path app = root.resolve(PREFIX + "app");
        List<String> lines = Files.readAllLines(app.resolve("Spawnhelm.cfg")).stream()
                .map(line -> line.replace("$ROOTDIR", root.toString()).replace("$APPDIR", app.toString()))
                .toList();
        List<Path> libraries = values(lines, "app.classpath=").map(Path::of).toList();
        assertEquals(2, libraries.size());
        Path runtime = values(lines, "app.runtime=").findFirst().map(Path::of).orElse(root.resolve(PREFIX + "runtime"));
        String version = Files.readString(libraries.getFirst()).substring("jar ".length());
        assertEquals("shared " + version, Files.readString(libraries.getLast()));
        assertEquals("modules " + version, Files.readString(runtime.resolve("lib/modules")));
        assertTrue(Files.exists(runtime.resolve(WINDOWS ? "bin/java.exe" : "bin/java")));
        assertEquals(
                List.of("-Djpackage.app-version=" + version, "-Dspawnhelm.portable=" + root),
                values(lines, "java-options=").toList()
        );
        return version;
    }

    private static Stream<String> values(List<String> lines, String key) {
        return lines.stream().filter(line -> line.startsWith(key)).map(line -> line.substring(key.length()));
    }

    private void assertStarts(String version) throws IOException {
        assertEquals(version, startedVersion());
        Map<String, String> files = files();
        own.forEach((name, content) -> assertEquals(content, files.get(name), name));
    }

    private Path java(String version) {
        return (version == null ? root : root.resolve("versions").resolve(version)).resolve(PREFIX + "runtime");
    }

    private PortableUpdate extract(String version, Path folder, TransferProgress progress) throws Exception {
        Path archive = FakeArchive.version(version, WINDOWS).write(temporary.resolve("archive"), WINDOWS);
        return PortableUpdate.extract(
                copy,
                portable,
                version,
                folder,
                archive,
                (command, expected) -> assertTrue(Files.exists(Path.of(command.getFirst())), command::toString),
                progress
        );
    }

    private PortableUpdate prepare(String version) throws Exception {
        return extract(version, portable.prepare(version), IGNORED);
    }

    @Test
    void replacesVersionInOneStep() throws Exception {
        PortableUpdate update = prepare("1.1.0");
        assertStarts("1.0.0");
        update.finish();
        assertStarts("1.1.0");

        // The old version is still complete until the new one has started.
        assertTrue(files().containsKey(PREFIX + "app/spawnhelm-1.0.0.jar"));
        portable.deleteOldVersions(java("1.1.0"), List.of());
        assertStarts("1.1.0");
        Map<String, String> left = files();
        left.keySet().removeAll(own.keySet());
        assertTrue(left.keySet().stream().allMatch(name -> name.startsWith("versions/1.1.0/")
                || List.of(PREFIX + "app/Spawnhelm.cfg", WINDOWS ? "Spawnhelm.exe" : "bin/Spawnhelm").contains(name)
        ), left::toString);
        assertFalse(Files.exists(root.resolve(PREFIX + "runtime/bin")));
    }

    @Test
    void updatesAgain() throws Exception {
        prepare("1.1.0").finish();
        portable.deleteOldVersions(java("1.1.0"), List.of());
        prepare("1.2.0").finish();
        assertStarts("1.2.0");
        portable.deleteOldVersions(java("1.2.0"), List.of());
        assertStarts("1.2.0");
        assertFalse(Files.exists(root.resolve("versions/1.1.0")));
    }

    /**
     * Wherever the extraction ends, the old version is untouched.
     */
    @Test
    void canceledExtractionChangesNothing() throws Exception {
        Map<String, String> before = files();
        int[] calls = new int[1];
        extract("1.1.0", portable.prepare("1.1.0"), share -> calls[0]++).discard();
        assertEquals(before, files());
        int total = calls[0];
        assertTrue(total > 1);
        for (int end = 1; end <= total; end++) {
            int last = end;
            calls[0] = 0;
            Path folder = portable.prepare("1.1.0");
            assertThrows(
                    InterruptedIOException.class,
                    () -> extract(
                            "1.1.0",
                            folder,
                            share -> {
                                if (++calls[0] == last) {
                                    throw new InterruptedIOException();
                                }
                            }
                    )
            );
            // As after a power failure: nothing was cleaned up, and the next start does it.
            assertStarts("1.0.0");
            new PortableFolder(copy).deleteOldVersions(java(null), List.of());
            assertEquals(before, files());
        }
    }

    @Test
    void interruptionBeforeLastStepKeepsOldVersion() throws Exception {
        Map<String, String> before = files();
        prepare("1.1.0");
        Files.delete(root.resolve("versions/1.1.0").resolve(PortableFolder.UNFINISHED));
        assertStarts("1.0.0");
        new PortableFolder(copy).deleteOldVersions(java(null), List.of());
        assertEquals(before, files());
    }

    @Test
    void failedLastStepKeepsOldVersion() throws Exception {
        PortableUpdate update = prepare("1.1.0");
        Path config = portable.config();
        String original = Files.readString(config);
        // Cannot be replaced by a file.
        Files.delete(config);
        Files.createDirectories(config.resolve("blocked"));
        assertThrows(IOException.class, update::finish);
        update.discard();
        Files.delete(config.resolve("blocked"));
        Files.delete(config);
        Files.writeString(config, original);
        assertStarts("1.0.0");
        assertFalse(Files.exists(root.resolve("versions/1.1.0")));
    }

    @Test
    void cleaningDoesNotTouchUpdateInProgress() throws Exception {
        PortableUpdate update = prepare("1.1.0");
        portable.deleteOldVersions(java(null), List.of());
        update.finish();
        assertStarts("1.1.0");
    }

    @Test
    void interruptedCleaningContinues() throws Exception {
        prepare("1.1.0").finish();
        // Some files are already gone.
        Files.delete(root.resolve(PREFIX + "app/spawnhelm-1.0.0.jar"));
        Files.delete(root.resolve(PREFIX + "runtime/lib/modules"));
        portable.deleteOldVersions(java("1.1.0"), List.of());
        assertStarts("1.1.0");
        assertFalse(Files.exists(root.resolve(PREFIX + "app/lib")));
        assertFalse(Files.exists(root.resolve(PREFIX + "app").resolve(PortableFolder.LIST)));
    }

    @Test
    void keepsJavaThatServersUse() throws Exception {
        prepare("1.1.0").finish();
        Path program = java(null).resolve("bin").resolve(WINDOWS ? "java.exe" : "java");
        portable.deleteOldVersions(java("1.1.0"), List.of(program));
        assertTrue(Files.exists(program));
        portable.deleteOldVersions(java("1.1.0"), List.of());
        assertFalse(Files.exists(program));
        assertStarts("1.1.0");
    }

    @Test
    void deletesNothingIfRunningVersionIsUnknown() throws Exception {
        prepare("1.1.0").finish();
        Map<String, String> before = files();
        portable.deleteOldVersions(temporary, List.of());
        assertEquals(before, files());
    }

    /**
     * The list is only a text file, which something else could have changed.
     */
    @Test
    void listCannotNameOtherFiles() throws Exception {
        prepare("1.1.0").finish();
        Files.writeString(temporary.resolve("outside.txt"), "outside");
        Files.writeString(
                root.resolve(PREFIX + "app").resolve(PortableFolder.LIST),
                "../outside.txt\ndata/servers.json\n" + PREFIX + "app/../../data/servers.json\n"
                        + PREFIX + "app/Spawnhelm.cfg\nversions/1.1.0/" + PREFIX + "runtime/lib/modules\n"
        );
        portable.deleteOldVersions(java("1.1.0"), List.of());
        assertStarts("1.1.0");
        assertTrue(Files.exists(temporary.resolve("outside.txt")));
    }

    @Test
    void usesAnotherFolderIfUserHasOne() throws Exception {
        Path mine = root.resolve("versions/1.1.0/mine.txt");
        Files.createDirectories(mine.getParent());
        Files.writeString(mine, "mine: versions/1.1.0/mine.txt");
        own.put("versions/1.1.0/mine.txt", "mine: versions/1.1.0/mine.txt");
        prepare("1.1.0").finish();
        assertStarts("1.1.0");
        portable.deleteOldVersions(java("1.1.0-2"), List.of());
        assertStarts("1.1.0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"app/Spawnhelm.cfg", "app/portable-files.txt", "app/lib/shared.jar"})
    void refusesIncompleteVersion(String missing) throws Exception {
        Path archive = FakeArchive.version("1.1.0", WINDOWS)
                .remove(PREFIX + missing)
                .write(temporary.resolve("archive"), WINDOWS);
        Path folder = portable.prepare("1.1.0");
        UserException failure = assertThrows(
                UserException.class,
                () -> PortableUpdate.extract(
                        copy,
                        portable,
                        "1.1.0",
                        folder,
                        archive,
                        (command, version) -> {
                        },
                        IGNORED
                )
        );
        assertEquals("error.update.format", failure.key());
        assertStarts("1.0.0");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "[Application]\n",
            "[Application]\napp.classpath=a\napp.mainclass=b\napp.splash=c\n",
            "[Application]\napp.classpath=a\napp.mainclass=b\n[Other]\n",
            "[Application]\napp.classpath=$BINDIR/a\napp.mainclass=b\n"
    })
    void refusesUnknownLauncherConfig(String text) {
        Path path = Path.of("a");
        assertEquals(
                "error.update.format",
                assertThrows(UserException.class, () -> LauncherConfig.relocate(text, path, path, path)).key()
        );
    }

    /**
     * Future versions of jpackage may write where the Java runtime is.
     */
    @Test
    void replacesNamedRuntime() throws Exception {
        String text = LauncherConfig.relocate(
                "[Application]\r\napp.runtime=$ROOTDIR/runtime\r\napp.classpath=$APPDIR/a\r\napp.mainclass=b\r\n",
                Path.of("versions/1"),
                Path.of("app"),
                Path.of("runtime")
        ).text();
        String version = "$ROOTDIR/versions/1".replace('/', File.separatorChar) + File.separator;
        assertEquals(
                "[Application]\napp.runtime=" + version + "runtime\napp.classpath=" + version + "app/a\n"
                        + "app.mainclass=b\n",
                text
        );
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void checksThatNewVersionRuns() throws Exception {
        Path java = Programs.script(temporary.resolve("java"), "echo 1.1.0\n");
        PortableUpdate.check(List.of(java.toString()), "1.1.0");
        for (String script : List.of("echo 1.0.0\n", "echo 1.1.0; exit 1\n", "exit 0\n")) {
            Programs.script(java, script);
            assertCheckFails(java);
        }
        Files.delete(java);
        assertCheckFails(java);
    }

    private static void assertCheckFails(Path java) {
        assertEquals(
                "error.update.check",
                assertThrows(
                        UserException.class,
                        () -> PortableUpdate.check(List.of(java.toString()), "1.1.0")
                ).key()
        );
    }
}
