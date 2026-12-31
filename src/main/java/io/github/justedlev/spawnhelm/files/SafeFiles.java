package io.github.justedlev.spawnhelm.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SafeFiles {

    /**
     * Puts the finished temporary file in the place of the target. Tests replace it to simulate failures.
     */
    @FunctionalInterface
    interface Replacement {

        void replace(Path temporary, Path target) throws IOException;
    }

    /**
     * Without {@code ATOMIC_MOVE}, Java deletes the old file first. If the application ended right then, the servers
     * would be gone, and the next start would begin with an empty list.
     */
    static final Replacement ATOMIC =
            (temporary, target) -> Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);

    /**
     * Replaces the file in one step, so an interrupted write never leaves it half-written or missing. If the file
     * system cannot do that, the write fails and the file stays as it was.
     *
     * <p>If several threads write the same file, the last one wins. Callers that read a file, change it, and write it
     * back must therefore take turns.
     */
    public static void write(Path file, byte[] content) throws IOException {
        write(file, content, ATOMIC);
    }

    static void write(Path file, byte[] content, Replacement replacement) throws IOException {
        Files.createDirectories(file.getParent());
        // Not Files.createTempFile: only the current user could read that file, but a server may run as another one.
        Path temporary = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        // Only a writer that created the file owns its cleanup.
        FileChannel opened = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            try (FileChannel channel = opened) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                // Otherwise, a power failure could leave the new name with content that never reached the disk.
                channel.force(true);
            }
            replacement.replace(temporary, file);
        } catch (IOException | RuntimeException | Error e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }
}
