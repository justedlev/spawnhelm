package io.github.justedlev.spawnhelm.files;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;

/**
 * Acts like a network drive that does not support file locks.
 */
public final class UnlockableDrive {

    private UnlockableDrive() {
    }

    public static AppStorage storage(Path home) {
        return new AppStorage(home.resolve(".spawnhelm"), home.resolve("Spawnhelm"), null) {

            @Override
            FileLock tryLock(FileChannel channel) throws IOException {
                throw new IOException("Function not implemented");
            }
        };
    }
}
