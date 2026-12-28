package io.github.justedlev.spawnhelm.files;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Acts like a network drive that does not support file locks.
 */
public final class UnlockableDrive {

    private UnlockableDrive() {
    }

    public static AppStorage storage(Path home) {
        return AppStorage.inHome(
                home, channel -> {
                    throw new IOException("Function not implemented");
                }
        );
    }
}
