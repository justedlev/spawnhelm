package io.github.justedlev.spawnkeeper.server;

import io.vavr.control.Try;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Decides whether two paths lead to the same folder. This reads the file system, which can be slow on network drives.
 *
 * <p>If both folders are available, the file system decides, so links, {@code ..}, and names that only differ in case
 * are recognized. Otherwise, only equal paths count: a guess could refuse a valid server.
 *
 * @param absolute the path without {@code ..}, or null if the saved text is not a path on this system
 * @param real     the path without links, or null if the folder is missing or cannot be reached
 */
record ServerFolder(Path absolute, Path real) {

    static ServerFolder of(Path directory) {
        Path real = Try.of(directory::toRealPath)
                .recover(IOException.class, e -> null)
                .get();
        return new ServerFolder(directory.toAbsolutePath().normalize(), real);
    }

    /**
     * Reads a saved folder. One damaged entry must not affect the other servers, so it is no error here.
     */
    static ServerFolder ofSaved(String directory) {
        if (directory == null) {
            return new ServerFolder(null, null);
        }
        return Try.of(() -> Path.of(directory))
                .map(ServerFolder::of)
                .recover(InvalidPathException.class, e -> new ServerFolder(null, null))
                .get();
    }

    boolean isAvailable() {
        return real != null;
    }

    boolean isSameAs(ServerFolder other) {
        if (real == null || other.real == null) {
            return absolute != null && absolute.equals(other.absolute);
        }
        if (real.equals(other.real)) {
            return true;
        }
        // Real paths can still differ, for example for mounted folders and for drives created with "subst" on Windows.
        return Try.of(() -> Files.isSameFile(real, other.real))
                .recover(IOException.class, e -> false)
                .get();
    }
}
