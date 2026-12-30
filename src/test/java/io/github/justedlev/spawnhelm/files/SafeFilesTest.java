package io.github.justedlev.spawnhelm.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SafeFilesTest {

    @TempDir
    Path directory;

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private List<String> files() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void createsAndReplacesFile() throws IOException {
        Path file = directory.resolve("new/servers.json");
        SafeFiles.write(file, bytes("first, and longer"));
        assertEquals("first, and longer", Files.readString(file));
        SafeFiles.write(file, bytes("second"));
        assertArrayEquals(bytes("second"), Files.readAllBytes(file));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList());
        }
    }

    @Test
    void failedReplacementKeepsOldFile() throws IOException {
        Path file = Files.writeString(directory.resolve("servers.json"), "old");
        IOException failure = new IOException("disk removed");
        IOException thrown = assertThrows(
                IOException.class,
                () -> SafeFiles.write(
                        file,
                        bytes("new"),
                        (temporary, target) -> {
                            // The new content is complete, and the old file is still in its place.
                            assertEquals("new", Files.readString(temporary));
                            assertEquals("old", Files.readString(target));
                            throw failure;
                        }
                )
        );
        assertSame(failure, thrown);
        assertEquals("old", Files.readString(file));
        assertEquals(List.of("servers.json"), files());
    }

    @Test
    void doesNotReplaceFileWithoutAtomicMove() throws IOException {
        Path file = Files.writeString(directory.resolve("servers.json"), "old");
        SafeFiles.Replacement unsupported = (temporary, target) -> {
            throw new AtomicMoveNotSupportedException(temporary.toString(), target.toString(), "not supported");
        };
        assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> SafeFiles.write(file, bytes("new"), unsupported)
        );
        assertEquals("old", Files.readString(file));
        Path missing = directory.resolve("settings.json");
        assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> SafeFiles.write(missing, bytes("new"), unsupported)
        );
        assertEquals(List.of("servers.json"), files());
    }

    @Test
    void failedCleanupDoesNotHideTheFailure() throws IOException {
        Path file = Files.writeString(directory.resolve("servers.json"), "old");
        IOException failure = new IOException("disk removed");
        IOException thrown = assertThrows(
                IOException.class,
                () -> SafeFiles.write(
                        file,
                        bytes("new"),
                        (temporary, target) -> {
                            // A folder with content cannot be deleted like a file.
                            Files.delete(temporary);
                            Files.writeString(Files.createDirectory(temporary).resolve("file"), "");
                            throw failure;
                        }
                )
        );
        assertSame(failure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals("old", Files.readString(file));
    }

    @Test
    void failedWriteKeepsTemporaryFileOfAnotherWriter() throws IOException {
        Path file = Files.writeString(directory.resolve("servers.json"), "old");
        SafeFiles.write(
                file,
                bytes("outer"),
                (temporary, target) -> {
                    assertThrows(
                            IOException.class,
                            () -> SafeFiles.write(
                                    file,
                                    bytes("inner"),
                                    (other, sameTarget) -> {
                                        assertNotEquals(temporary, other);
                                        throw new IOException("disk removed");
                                    }
                            )
                    );
                    assertEquals("outer", Files.readString(temporary));
                    SafeFiles.ATOMIC.replace(temporary, target);
                }
        );
        assertEquals("outer", Files.readString(file));
        assertEquals(List.of("servers.json"), files());
    }

    @Test
    void concurrentWritersLeaveOneCompleteFile() throws Exception {
        Path file = directory.resolve("servers.json");
        List<String> contents = Stream.of("a", "b", "c", "d").map(letter -> letter.repeat(50_000)).toList();
        CyclicBarrier together = new CyclicBarrier(contents.size());
        try (ExecutorService writers = Executors.newFixedThreadPool(contents.size())) {
            List<Future<?>> results = new ArrayList<>();
            for (String content : contents) {
                results.add(writers.submit(() -> {
                    SafeFiles.write(
                            file,
                            bytes(content),
                            (temporary, target) -> {
                                // All temporary files exist at the same time.
                                await(together);
                                synchronized (together) {
                                    // Windows can refuse to replace a file that another thread replaces right now.
                                    SafeFiles.ATOMIC.replace(temporary, target);
                                }
                            }
                    );
                    return null;
                }));
            }
            for (Future<?> result : results) {
                result.get();
            }
        }
        assertTrue(contents.contains(Files.readString(file)));
        assertEquals(List.of("servers.json"), files());
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void newFileHasTheUsualPermissions() throws IOException {
        Path usual = Files.writeString(directory.resolve("usual"), "");
        assumeTrue(Files.getFileStore(usual).supportsFileAttributeView("posix"), "Only for POSIX file systems");
        Path file = directory.resolve("server.properties");
        SafeFiles.write(file, bytes("new"));
        assertEquals(Files.getPosixFilePermissions(usual), Files.getPosixFilePermissions(file));
    }
}
