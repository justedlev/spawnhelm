package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortableArchiveTest {

    @TempDir
    Path temporary;

    private Path target;

    @BeforeEach
    void setUp() throws IOException {
        target = Files.createDirectory(temporary.resolve("target"));
    }

    private void extract(Path archive, boolean zip) throws Exception {
        new PortableArchive(target, List.of(Path.of("app"), Path.of("runtime"))).extract(
                archive,
                zip,
                share -> {
                }
        );
    }

    private List<String> extracted() throws IOException {
        try (Stream<Path> files = Files.walk(temporary)) {
            return files
                    .filter(Files::isRegularFile)
                    .map(file -> temporary.relativize(file).toString().replace('\\', '/'))
                    .filter(name -> !name.equals("archive"))
                    .sorted()
                    .toList();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void extractsOnlyChosenFolders(boolean zip) throws Exception {
        String longName = "runtime/" + "long/".repeat(30) + "file";
        Path archive = new FakeArchive()
                .add("app/a.txt", "a")
                .add("Spawnhelm.exe", "launcher")
                .add("application/b.txt", "b")
                .add(longName, "x".repeat(100_000))
                .write(temporary.resolve("archive"), zip);
        extract(archive, zip);
        assertEquals(List.of("target/app/a.txt", "target/" + longName), extracted());
        assertEquals("a", Files.readString(target.resolve("app/a.txt")));
        assertEquals(100_000, Files.size(target.resolve(longName)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Spawnhelm/../../evil",
            "Spawnhelm/app/../../../evil",
            "Spawnhelm/app/./evil",
            "Spawnhelm/app//evil",
            "Spawnhelm//evil",
            "/evil",
            "evil",
            "Other/app/evil",
            "Spawnhelm/app\\..\\..\\evil",
            "Spawnhelm/C:/evil",
            "Spawnhelm/app/file:stream",
            "Spawnhelm/app/line\nbreak"
    })
    void refusesUnsafeNames(String name) throws Exception {
        for (boolean zip : new boolean[]{true, false}) {
            Path archive = new FakeArchive().addExactly(name, "x").write(temporary.resolve("archive"), zip);
            assertEquals(
                    "error.update.format",
                    assertThrows(UserException.class, () -> extract(archive, zip)).key()
            );
            assertEquals(List.of(), extracted());
        }
    }

    @Test
    void neverReplacesFiles() throws Exception {
        Files.createDirectory(target.resolve("app"));
        Files.writeString(target.resolve("app/a.txt"), "mine");
        Path archive = new FakeArchive().add("app/a.txt", "x").write(temporary.resolve("archive"), true);
        assertThrows(FileAlreadyExistsException.class, () -> extract(archive, true));
        assertEquals("mine", Files.readString(target.resolve("app/a.txt")));
    }

    private Path tar(byte[]... entries) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        try (OutputStream archive = new GZIPOutputStream(content)) {
            for (byte[] entry : entries) {
                archive.write(entry);
            }
        }
        return Files.write(temporary.resolve("archive"), content.toByteArray());
    }

    private static byte[] file(String name, String content) {
        return FakeArchive.tar(name, '0', "", content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * tar writes a file with several names only once.
     */
    @Test
    void copiesLinkedFiles() throws Exception {
        extract(
                tar(
                        file("Spawnhelm/runtime/a", "a"),
                        FakeArchive.tar("Spawnhelm/runtime/legal/b", '1', "Spawnhelm/runtime/a", new byte[0]),
                        new byte[1024]
                ),
                false
        );
        assertEquals("a", Files.readString(target.resolve("runtime/legal/b")));
    }

    /**
     * Symbolic links, devices, and hard links to files outside of the target.
     */
    @ParameterizedTest
    @ValueSource(strings = {"2", "3", "4", "6", "7", "x", "S", "K", "1"})
    void refusesOtherEntries(String type) throws Exception {
        Path archive = tar(
                FakeArchive.tar("Spawnhelm/app/link", type.charAt(0), "../../../etc/passwd", new byte[0]),
                new byte[1024]
        );
        assertEquals("error.update.format", assertThrows(UserException.class, () -> extract(archive, false)).key());
        assertEquals(List.of(), extracted());
    }

    @Test
    void noticesTruncatedArchive() throws Exception {
        assertThrows(IOException.class, () -> extract(tar(file("Spawnhelm/app/a", "a")), false));
        Path archive = FakeArchive.version("1.0.0", true).write(temporary.resolve("archive"), false);
        byte[] content = Files.readAllBytes(archive);
        Files.write(archive, Arrays.copyOf(content, content.length / 2));
        Files.delete(target.resolve("app/a"));
        assertThrows(IOException.class, () -> extract(archive, false));
    }

    @Test
    void stopsWhenCanceled() throws Exception {
        Path archive = new FakeArchive().add("app/a.txt", "a").write(temporary.resolve("archive"), true);
        assertThrows(
                InterruptedIOException.class,
                () -> new PortableArchive(target, List.of(Path.of("app"))).extract(
                        archive,
                        true,
                        share -> {
                            throw new InterruptedIOException();
                        }
                )
        );
        assertEquals(List.of(), extracted());
    }

    /**
     * With the program and the options of {@code packaging/build-installer.sh}.
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void readsArchiveOfRealTar() throws Exception {
        Path source = temporary.resolve("source");
        new FakeArchive()
                .add("app/a.txt", "a")
                .add("app/ä/" + "long".repeat(40), "b")
                .extract(source.resolve("Spawnhelm"));
        Programs.script(source.resolve("Spawnhelm/runtime/bin/java"), "exit 0\n");
        Files.createLink(source.resolve("Spawnhelm/runtime/copy"), source.resolve("Spawnhelm/app/a.txt"));
        Files.createSymbolicLink(source.resolve("Spawnhelm/runtime/link"), source.resolve("Spawnhelm/app/a.txt"));
        Path archive = temporary.resolve("archive");
        Process tar = new ProcessBuilder(
                "tar",
                "--format=gnu",
                "-czhf",
                archive.toString(),
                "-C",
                source.toString(),
                "Spawnhelm"
        ).inheritIO().start();
        assertEquals(0, tar.waitFor());
        extract(archive, false);
        assertEquals("a", Files.readString(target.resolve("runtime/copy")));
        assertEquals("a", Files.readString(target.resolve("runtime/link")));
        assertFalse(Files.isSymbolicLink(target.resolve("runtime/link")));
        assertEquals("b", Files.readString(target.resolve("app/ä/" + "long".repeat(40))));
        assertTrue(Files.isExecutable(target.resolve("runtime/bin/java")));
        assertFalse(Files.isExecutable(target.resolve("app/a.txt")));
    }
}
