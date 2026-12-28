package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Takes over the data of version 1.2.0 and earlier, when the application was called Spawnkeeper. Do not change the old
 * names here.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OldData {

    static final String DIRECTORY = ".spawnkeeper";
    static final String SERVERS_DIRECTORY = "Spawnkeeper";
    private static final String CONFIGURATION = "spawnkeeper.properties";
    private static final String LOCK = "spawnkeeper.lock";
    /**
     * Until version 1.2.1, the log files had these names, first with the old name of the application.
     */
    private static final Pattern LOG = Pattern.compile("spawn(keeper|helm)\\.\\d+\\.log", Pattern.CASE_INSENSITIVE);

    /**
     * Gives the old data folder its new name, in a single step, so an interruption cannot leave a part of the data.
     *
     * @throws UserException if the data stays where it is. Nothing may be loaded then, because the list would be empty
     */
    static void moveFolder(Path old, Path current) throws UserException {
        if (!Files.isDirectory(old)) {
            return;
        }
        if (Files.exists(current)) {
            if (hasServers(old) && !hasServers(current)) {
                throw new UserException("error.data.twice", old, current);
            }
            return;
        }
        try {
            checkClosed(old.resolve(LOCK));
            Files.move(old, current, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UserException("error.data.move", old, current);
        }
    }

    /**
     * Whether an older version used this name for a file in the data folder, where it may still be.
     */
    static boolean isFile(String name) {
        return Stream.of(CONFIGURATION, LOCK).anyMatch(name::equalsIgnoreCase) || LOG.matcher(name).matches();
    }

    private static boolean hasServers(Path directory) {
        return Files.exists(directory.resolve(AppStorage.SERVERS));
    }

    /**
     * Releases the lock again before the move, because Windows does not rename a folder with an open file. There, an old
     * version that starts in between only makes the move fail.
     */
    private static void checkClosed(Path file) throws IOException, UserException {
        if (!Files.exists(file)) {
            return;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            if (isLocked(channel)) {
                throw new UserException("error.data.old-open");
            }
        }
    }

    private static boolean isLocked(FileChannel channel) {
        try (FileLock lock = channel.tryLock()) {
            return lock == null;
        } catch (IOException e) {
            // Some network drives do not support locks, and the old version starts there too.
            return false;
        }
    }

    /**
     * Gives the technical settings of the user their new name. This is a step of its own, so that it is repeated after
     * an interruption, and because users of the portable version move the folder themselves.
     */
    static void renameConfiguration(Path directory) throws UserException {
        Path old = directory.resolve(CONFIGURATION);
        Path current = directory.resolve(Configuration.FILE);
        if (!Files.exists(old) || Files.exists(current)) {
            return;
        }
        try {
            Files.move(old, current, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UserException("error.data.move-file", old, current);
        }
    }
}
