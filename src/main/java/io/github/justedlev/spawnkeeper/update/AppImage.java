package io.github.justedlev.spawnkeeper.update;

import java.nio.file.Path;

/**
 * The folders of the application, as jpackage creates them.
 *
 * @param root    contains everything, and nothing else in an installed version
 * @param app     the jar files, and the configuration that the launcher reads
 * @param runtime the included Java
 */
record AppImage(Path root, Path app, Path runtime) {

    static AppImage in(Path root, boolean windows) {
        Path parent = windows ? root : root.resolve("lib");
        return new AppImage(root, parent.resolve("app"), parent.resolve("runtime"));
    }

    /**
     * @param launcher the program that starts the application. On Linux, it is in the folder {@code bin}.
     */
    static AppImage of(Path launcher, boolean windows) {
        Path folder = launcher.getParent();
        return in(windows ? folder : folder.getParent(), windows);
    }

    Path configuration() {
        return app.resolve("Spawnkeeper.cfg");
    }
}
