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
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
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

    private static final FileAttribute<Set<PosixFilePermission>> OWNER_ONLY =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));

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

    /**
     * Like {@link #write(Path, byte[])}, but only the current user can read the file. Drives and systems without these
     * permissions use those of the folder.
     */
    static void writePrivate(Path file, byte[] content) throws IOException {
        Files.createDirectories(file.getParent());
        boolean posix = Files.getFileStore(file.getParent()).supportsFileAttributeView(PosixFileAttributeView.class);
        write(file, content, ATOMIC, posix ? new FileAttribute<?>[]{OWNER_ONLY} : new FileAttribute<?>[0]);
    }

    static void write(Path file, byte[] content, Replacement replacement) throws IOException {
        write(file, content, replacement, new FileAttribute<?>[0]);
    }

    private static void write(Path file, byte[] content, Replacement replacement, FileAttribute<?>[] attributes)
            throws IOException {
        Files.createDirectories(file.getParent());
        // Not Files.createTempFile: only the current user could read that file, but a server may run as another one.
        Path temporary = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        // Only a writer that created the file owns its cleanup.
        FileChannel opened = FileChannel.open(
                temporary,
                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                attributes
        );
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
