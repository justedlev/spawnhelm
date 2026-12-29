package io.github.justedlev.spawnhelm.files;

import java.nio.file.Path;

/**
 * The data folder of the installed version, which depends on the system that runs the tests.
 */
public final class DataFolder {

    private DataFolder() {
    }

    public static Path of(Path home) {
        return AppStorage.inHome(home).configurationFile().getParent();
    }
}
