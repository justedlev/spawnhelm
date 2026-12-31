package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.Map;

/**
 * The files of a world outside the folder of a server, and copying them into one. Only reads the original world.
 *
 * <p>Follows links as {@link Backups} does, so the copy is complete and has no links itself. Two objects are equal if
 * the world has not changed between them.
 *
 * @param files all files with their paths in the world, including {@value #LOCK}, which Minecraft changes when it opens
 *              the world
 */
public record WorldFiles(Path world, Map<Path, State> files) {

    /**
     * The server creates its own one.
     */
    private static final String LOCK = "session.lock";
    private static final int BUFFER = 64 * 1024;

    record State(long size, FileTime modified) {
    }

    /**
     * Lists the files. Fails if a link is broken, or leads to a folder around it or to the folder of the server.
     *
     * @param server the folder of the new server, which can be missing
     */
    public static WorldFiles of(Path world, Path server, TransferProgress progress) throws IOException, UserException {
        if (!Files.isDirectory(world)) {
            throw new UserException("error.world.gone", world);
        }
        ZipFolders.check(
                world,
                Files.isDirectory(server) ? server : null,
                path -> false,
                "error.world",
                bytes -> progress.accept(0)
        );
        Map<Path, State> files = new HashMap<>();
        ZipFolders.walk(
                world,
                path -> false,
                bytes -> progress.accept(0),
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        if (attributes.isRegularFile()) {
                            files.put(
                                    world.relativize(file),
                                    new State(attributes.size(), attributes.lastModifiedTime())
                            );
                        }
                        return FileVisitResult.CONTINUE;
                    }
                }
        );
        return new WorldFiles(world, Map.copyOf(files));
    }

    /**
     * How many bytes the files have.
     */
    public long size() {
        return files.values().stream().mapToLong(State::size).sum();
    }

    /**
     * Copies the world to a new folder. If this fails, the caller has to delete what is there.
     */
    public void copyTo(Path target, TransferProgress progress) throws IOException {
        long total = Math.max(1, size());
        long[] done = new long[1];
        ZipFolders.walk(
                world,
                path -> false,
                bytes -> progress.accept(Math.min(1, (double) done[0] / total)),
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                            throws IOException {
                        Files.createDirectory(target.resolve(world.relativize(directory).toString()));
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                        if (attributes.isSymbolicLink()) {
                            // Only links that cannot be followed get here. This one broke after the check.
                            throw new NoSuchFileException(file.toString());
                        }
                        if (attributes.isRegularFile() && !file.endsWith(LOCK)) {
                            copy(file, target.resolve(world.relativize(file).toString()));
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    /**
                     * Creates a file with the usual permissions of a new one, because the original can be read-only.
                     */
                    private void copy(Path file, Path copy) throws IOException {
                        byte[] buffer = new byte[BUFFER];
                        try (
                                InputStream input = Files.newInputStream(file);
                                OutputStream output = Files.newOutputStream(copy)
                        ) {
                            int length;
                            while ((length = input.read(buffer)) > 0) {
                                output.write(buffer, 0, length);
                                done[0] += length;
                                progress.accept(Math.min(1, (double) done[0] / total));
                            }
                        }
                    }
                }
        );
    }
}
