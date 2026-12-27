package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.UserException;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Reserves a data folder for this process. Keep the object: an unreachable channel would be closed and lose its lock.
 * The operating system releases the lock, also after a crash.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class DataLock implements AutoCloseable {

    static final String FILE = "spawnkeeper.lock";

    private final FileChannel channel;

    /**
     * If the file system reports that it cannot lock, the folder counts as reserved, without any protection from
     * another copy. Every other failure is an error.
     *
     * @throws UserException if another copy uses the folder, or if the lock file cannot be created
     */
    static DataLock take(Path directory) throws UserException {
        FileChannel channel;
        try {
            Files.createDirectories(directory);
            channel = FileChannel.open(directory.resolve(FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new UserException("error.data.read-only", directory);
        }
        DataLock lock = new DataLock(channel);
        boolean locked;
        try {
            locked = channel.tryLock() != null;
        } catch (IOException e) {
            // Some network drives do not support locks. Refusing to start there would lock users out of their servers.
            locked = true;
        }
        if (!locked) {
            lock.close();
            throw new UserException("error.already-open", directory);
        }
        return lock;
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException e) {
            // Nothing was written, and the lock ends with the process at the latest.
            LOG.warn("The lock file was not closed", e);
        }
    }
}
