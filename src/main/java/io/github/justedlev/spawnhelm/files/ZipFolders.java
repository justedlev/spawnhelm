package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Puts folders into zip files and gets them out again, for backups and for exported servers.
 *
 * <p>Zipping follows links, so the archive contains the files that the server sees. Unzipping never creates a link.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ZipFolders {

    private static final int BUFFER = 64 * 1024;

    /**
     * An entry of an archive leads out of the folder, or cannot be a path on this system.
     */
    static final class UnsafePathException extends IOException {

        private UnsafePathException(String name) {
            super("Unsafe path in archive: " + name);
        }
    }

    /**
     * Follows the zipping, and stops it with an exception.
     */
    interface Reading {

        /**
         * @param bytes how much was read since the last call. 0 before each file or folder.
         */
        void read(int bytes) throws IOException;

        /**
         * Called before a file gets into the archive, to add more about it to the entry.
         */
        default void adding(ZipEntry entry, BasicFileAttributes attributes) {
        }
    }

    /**
     * Follows the unzipping, and stops it with an exception.
     */
    interface Writing {

        /**
         * @param bytes how much is about to be written. 0 before each file or folder.
         */
        void write(int bytes) throws IOException, UserException;

        /**
         * Called after a file is complete.
         */
        default void written(ZipEntry entry, Path file) throws IOException {
        }
    }

    /**
     * Whether this is a link to something that does not exist. Unlike a symbolic link check, it covers junctions.
     */
    static boolean isBrokenLink(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.exists(path);
    }

    /**
     * Fails if a folder has broken links, or links to a directory around it or around the archive.
     *
     * @param archives where the archive is going to be, or null if there will be none
     * @param skipped  what does not get into the archive
     * @param errors   the first part of the text keys of the errors
     * @return how many bytes the files have
     */
    static long check(Path folder, Path archives, Predicate<Path> skipped, String errors, Reading reading)
            throws IOException, UserException {
        long[] size = new long[1];
        UserException[] problem = new UserException[1];
        walk(
                folder,
                skipped,
                reading,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path dir,
                            BasicFileAttributes attributes
                    ) throws IOException {
                        // The archive would contain itself and, for a backup, all older ones.
                        return archives != null && Files.isSameFile(dir, archives)
                                ? stop(".link-loop", dir) : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        size[0] += attributes.isRegularFile() ? attributes.size() : 0;
                        return check(file);
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) {
                        // Other failures are left to the copying, because a running server may just have deleted the
                        // file.
                        return e instanceof FileSystemLoopException ? stop(".link-loop", file) : check(file);
                    }

                    private FileVisitResult check(Path file) {
                        return isBrokenLink(file) ? stop(".link-broken", file) : FileVisitResult.CONTINUE;
                    }

                    private FileVisitResult stop(String key, Path link) {
                        problem[0] = new UserException(errors + key, link);
                        return FileVisitResult.TERMINATE;
                    }
                }
        );
        if (problem[0] != null) {
            throw problem[0];
        }
        return size[0];
    }

    /**
     * Adds a folder with everything in it.
     *
     * @param root   the names of the entries are relative to this folder
     * @param prefix what the names of the entries begin with
     * @return the number of files added
     */
    static int add(
            ZipOutputStream zip,
            Path root,
            Path folder,
            String prefix,
            Predicate<Path> skipped,
            Reading reading
    ) throws IOException {
        int[] count = new int[1];
        walk(
                folder,
                skipped,
                reading,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path dir,
                            BasicFileAttributes attributes
                    ) throws IOException {
                        if (!dir.equals(root)) {
                            zip.putNextEntry(new ZipEntry(prefix + entryName(root, dir) + "/"));
                            zip.closeEntry();
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                        if (attributes.isSymbolicLink()) {
                            // Only links that cannot be followed get here. This one broke after the check.
                            throw new NoSuchFileException(file.toString());
                        }
                        // The running server holds an exclusive lock on session.lock and recreates it on start.
                        if (attributes.isRegularFile() && !file.endsWith("session.lock")) {
                            ZipEntry entry = new ZipEntry(prefix + entryName(root, file));
                            reading.adding(entry, attributes);
                            zip.putNextEntry(entry);
                            copy(file, zip, reading);
                            zip.closeEntry();
                            count[0]++;
                        }
                        return FileVisitResult.CONTINUE;
                    }
                }
        );
        return count[0];
    }

    /**
     * Extracts the rest of an archive. Never writes outside of the target, which must not contain links.
     *
     * @param prefix what the names of all entries have to begin with. It is left out in the target.
     * @return the number of entries
     */
    static int extract(ZipInputStream zip, Path target, String prefix, Writing writing)
            throws IOException, UserException {
        int count = 0;
        byte[] buffer = new byte[BUFFER];
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null) {
            writing.write(0);
            Path path = resolve(target, prefix, entry.getName());
            if (entry.isDirectory()) {
                Files.createDirectories(path);
            } else {
                Files.createDirectories(path.getParent());
                try (OutputStream output = Files.newOutputStream(path)) {
                    int length;
                    while ((length = zip.read(buffer)) > 0) {
                        writing.write(length);
                        output.write(buffer, 0, length);
                    }
                }
                writing.written(entry, path);
            }
            count++;
        }
        return count;
    }

    private static Path resolve(Path target, String prefix, String name) throws UnsafePathException {
        if (!name.startsWith(prefix)) {
            throw new UnsafePathException(name);
        }
        try {
            Path path = target.resolve(name.substring(prefix.length())).normalize();
            if (path.startsWith(target)) {
                return path;
            }
        } catch (InvalidPathException e) {
            // Reported below, like a path that leads out of the folder.
        }
        throw new UnsafePathException(name);
    }

    /**
     * Visits everything in a folder that is not skipped, also behind links. A link to a directory around it is reported
     * as a failure.
     */
    static void walk(Path folder, Predicate<Path> skipped, Reading reading, SimpleFileVisitor<Path> visitor)
            throws IOException {
        Files.walkFileTree(
                folder,
                Set.of(FileVisitOption.FOLLOW_LINKS),
                Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path dir,
                            BasicFileAttributes attributes
                    ) throws IOException {
                        reading.read(0);
                        return skipped.test(dir)
                                ? FileVisitResult.SKIP_SUBTREE : visitor.preVisitDirectory(dir, attributes);
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                        reading.read(0);
                        return skipped.test(file) ? FileVisitResult.CONTINUE : visitor.visitFile(file, attributes);
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                        return skipped.test(file) ? FileVisitResult.CONTINUE : visitor.visitFileFailed(file, e);
                    }
                }
        );
    }

    private static void copy(Path file, ZipOutputStream zip, Reading reading) throws IOException {
        byte[] buffer = new byte[BUFFER];
        try (InputStream input = Files.newInputStream(file)) {
            int length;
            while ((length = input.read(buffer)) > 0) {
                zip.write(buffer, 0, length);
                reading.read(length);
            }
        }
    }

    private static String entryName(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }
}
