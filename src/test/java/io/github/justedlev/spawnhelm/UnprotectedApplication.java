package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.files.UnlockableDrive;

import java.nio.file.Path;

/**
 * The application with its data on a drive that does not support file locks.
 */
public final class UnprotectedApplication {

    private UnprotectedApplication() {
    }

    public static SpawnhelmApplication create(Path home) {
        return new SpawnhelmApplication(new ServerRuntime(Startup.reserve(UnlockableDrive.storage(home))));
    }
}
