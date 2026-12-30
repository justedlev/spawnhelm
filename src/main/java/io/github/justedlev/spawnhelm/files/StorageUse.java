package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Stream;

/**
 * How much space a server uses, in bytes. What is not known is empty, for example the size of a world that is a link:
 * links are never followed, because they can lead to anything.
 *
 * @param worlds  all worlds together
 * @param backups the folder with the backups, including worlds that a restore replaced
 * @param total   the whole folder of the server, with the worlds and backups in it
 * @param free    what is left on the disk with that folder
 */
public record StorageUse(OptionalLong worlds, OptionalLong backups, OptionalLong total, OptionalLong free) {

    private static final long MEGABYTE = 1024 * 1024;

    public static final StorageUse UNKNOWN = new StorageUse(
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty()
    );

    /**
     * Measures the folder of a server, which can take long. Files that disappear meanwhile are left out. Interrupting
     * the thread stops it with an {@link java.io.InterruptedIOException}.
     */
    public static StorageUse measure(Path serverDirectory) throws IOException {
        try {
            // The user chose this folder, so it may be a link itself.
            return measureFolder(serverDirectory.toRealPath());
        } catch (NoSuchFileException e) {
            // The server was deleted, or its disk is not connected.
            return UNKNOWN;
        }
    }

    private static StorageUse measureFolder(Path folder) throws IOException {
        Set<String> worldNames = ServerLayout.worldNames(folder);
        long total = 0;
        long worlds = 0;
        long backups = 0;
        boolean worldFound = false;
        boolean worldLinked = false;
        boolean backupsLinked = false;
        for (Path entry : FileTree.children(folder)) {
            BasicFileAttributes attributes;
            boolean world;
            try {
                attributes = FileTree.attributes(entry);
                world = ServerLayout.isWorld(entry, worldNames);
            } catch (IOException e) {
                // It has just been deleted, or it cannot be read.
                continue;
            }
            long size = FileTree.size(entry);
            boolean linked = !FileTree.isRealDirectory(attributes);
            total += size;
            if (world) {
                worlds += size;
                worldFound = true;
                worldLinked |= linked;
            } else if (entry.endsWith(Backups.DIRECTORY)) {
                backups = size;
                backupsLinked = linked;
            }
        }
        // Without a world, the server has not created it yet, or it is in a place that is not recognized.
        return new StorageUse(
                sizeIf(worldFound && !worldLinked, worlds),
                sizeIf(!backupsLinked, backups),
                OptionalLong.of(total),
                free(folder)
        );
    }

    private static OptionalLong sizeIf(boolean known, long size) {
        if (!known) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(size);
    }

    /**
     * Fails if new files would not leave enough free space on the disk.
     *
     * @param folder where the files are going to be. It can be missing.
     */
    public static void checkSpace(Path folder, long size) throws UserException {
        OptionalLong free = Stream.iterate(folder.toAbsolutePath(), path -> path != null, Path::getParent)
                .filter(Files::isDirectory)
                .findFirst()
                .map(StorageUse::free)
                .orElseGet(OptionalLong::empty);
        // Some drives do not tell how much space is free, which is no reason to refuse.
        checkSpace(size, free.orElse(Long.MAX_VALUE));
    }

    static void checkSpace(long size, long free) throws UserException {
        if (size > free - ServerArchive.FREE_RESERVE) {
            throw new UserException("error.client.space", Math.ceilDiv(size, MEGABYTE), Math.max(0, free) / MEGABYTE);
        }
    }

    static OptionalLong free(Path folder) {
        try {
            return OptionalLong.of(Files.getFileStore(folder).getUsableSpace());
        } catch (IOException e) {
            // Some network drives do not tell it. The other values are still useful.
            return OptionalLong.empty();
        }
    }
}
