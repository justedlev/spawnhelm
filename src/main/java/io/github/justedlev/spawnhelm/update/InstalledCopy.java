package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.files.LocalSystem;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * The copy of Spawnhelm that is running.
 *
 * @param launcher the program that starts it
 */
public record InstalledCopy(PackageType type, Path launcher) {

    /**
     * Set by {@code packaging/build-installer.sh}. Versions up to 1.2.1 and development builds do not have it.
     */
    private static final String TYPE_PROPERTY = "spawnhelm.package";
    /**
     * Set by the launcher that jpackage creates.
     */
    private static final String LAUNCHER_PROPERTY = "jpackage.app-path";

    /**
     * Finds nothing if this copy does not know how it was installed. It can then only show a link to a new version.
     */
    public static Optional<InstalledCopy> current() {
        return Optional.ofNullable(System.getProperty(TYPE_PROPERTY))
                .flatMap(PackageType::of)
                .filter(type -> type.isWindows() == LocalSystem.isWindows())
                .flatMap(type -> Optional.ofNullable(System.getProperty(LAUNCHER_PROPERTY))
                        .map(Path::of)
                        .filter(Files::isRegularFile)
                        .map(launcher -> new InstalledCopy(type, launcher.toAbsolutePath().normalize())));
    }

    /**
     * The folder with the launcher, the Java runtime, and all other files of the application.
     */
    Path folder() {
        return type.isWindows() ? launcher.getParent() : launcher.getParent().getParent();
    }

    /**
     * Whether a program from this folder is running that does not belong to this copy, such as a server that was
     * started with the Java of Spawnhelm and has outlived it. Replacing its files could stop or damage it.
     */
    boolean isUsedByOthers() {
        return isUsedByOthers(folder());
    }

    static boolean isUsedByOthers(Path folder) {
        ProcessHandle current = ProcessHandle.current();
        // On Windows, the launcher waits for a second process of itself, which runs Java.
        long parent = current.parent().map(ProcessHandle::pid).orElse(-1L);
        return ProcessHandle.allProcesses()
                .filter(process -> process.pid() != current.pid() && process.pid() != parent)
                .flatMap(process -> process.info().command().stream())
                .anyMatch(command -> Path.of(command).startsWith(folder));
    }
}
