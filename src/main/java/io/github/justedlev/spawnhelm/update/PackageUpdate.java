package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.files.Checksums;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Installs a new version with the installer for Windows, or with the package manager of Linux.
 *
 * <p>Linux replaces the files while Spawnhelm is open, so that it can explain a refusal without closing. Programs keep
 * the files that they have opened. Windows cannot do this, so its installer runs after Spawnhelm has ended.
 */
@Slf4j
@RequiredArgsConstructor
final class PackageUpdate implements PreparedUpdate {

    /**
     * What pkexec returns if the user closes its window, or if nobody could be asked or has the rights.
     */
    private static final Set<Integer> REFUSED = Set.of(126, 127);

    private final InstalledCopy copy;
    private final String version;
    private final Release.File expected;
    /**
     * The only file in its folder, which other users cannot change.
     */
    private final Path file;
    /**
     * The folder with the programs of Linux.
     */
    private final Path programs;
    /**
     * Null until the beginning.
     */
    private Relaunch relaunch;
    private volatile boolean canceled;

    /**
     * Fails if the user could not be asked for administrator rights. Call it before the download.
     */
    static void checkPossible(PackageType type, Path programs) throws UserException {
        if (!type.isWindows() && !Files.isExecutable(programs.resolve("pkexec"))) {
            throw new UserException("error.update.no-pkexec");
        }
    }

    @Override
    public void begin() throws IOException, InterruptedException, UserException {
        // Again, because some time has passed since the download.
        // Another try cannot succeed after a change, because the file is deleted, and says the same again.
        if (Files.notExists(file) || !Checksums.of(file, "SHA-256").equals(expected.sha256())) {
            discard();
            throw new UserException("error.update.changed");
        }
        if (copy.isUsedByOthers()) {
            throw new UserException("error.update.in-use", copy.folder());
        }
        if (canceled) {
            throw new InterruptedIOException("Canceled by the user");
        }
        long app = ProcessHandle.current().pid();
        try {
            if (copy.type().isWindows()) {
                relaunch = Relaunch.onWindows(app, copy.launcher(), copy.folder(), file, version);
            } else {
                openLibraries();
                relaunch = Relaunch.onLinux(app, copy.launcher(), installCommand(), () -> canceled);
                LOG.info("Version {} was installed", version);
            }
        } catch (Relaunch.InstallException e) {
            LOG.warn("Version {} was not installed, exit code {}", version, e.exitCode);
            throw failure(e);
        }
    }

    /**
     * Only has an effect as long as the system asks for the password.
     */
    @Override
    public void cancel() {
        canceled = true;
    }

    @Override
    public boolean isInstalled() {
        return relaunch != null && !copy.type().isWindows();
    }

    private UserException failure(Relaunch.InstallException e) {
        if (copy.type().isWindows()) {
            return new UserException("error.update.process");
        }
        return REFUSED.contains(e.exitCode)
                ? new UserException("error.update.refused") : new UserException("error.update.failed", e.output);
    }

    /**
     * Java opens a library when it first looks for a class in it. After the installation, it would find the one of the
     * new version, or none. Looking for something that does not exist opens all of them.
     */
    private static void openLibraries() throws IOException {
        PackageUpdate.class.getClassLoader().getResources("spawnhelm/none").hasMoreElements();
    }

    /**
     * The package managers check the dependencies before they change anything. Without its own agent, pkexec fails if
     * the desktop cannot ask for the password, and does not wait for it in a terminal that nobody sees.
     */
    private List<String> installCommand() {
        return Stream.of(
                List.of(program("pkexec"), "--disable-internal-agent"),
                packageManager(),
                List.of(file.toString())
        ).flatMap(List::stream).toList();
    }

    private List<String> packageManager() {
        if (copy.type() == PackageType.DEB) {
            // Updates of the system often run in the background, so wait a minute for them.
            return List.of(program("apt-get"), "install", "-y", "--no-remove", "-o", "DPkg::Lock::Timeout=60");
        }
        if (Files.isExecutable(programs.resolve("dnf"))) {
            return List.of(program("dnf"), "install", "-y");
        }
        // Unlike the others, rpm refuses a version that is already installed. The user may have canceled the restart.
        return List.of(program("rpm"), "--upgrade", "--replacepkgs");
    }

    private String program(String name) {
        return programs.resolve(name).toString();
    }

    @Override
    public void finish() {
        if (!copy.type().isWindows()) {
            // On Windows, the process that waits still needs the installer.
            delete();
        }
    }

    @Override
    public void discard() {
        if (relaunch != null) {
            relaunch.cancel();
        }
        delete();
    }

    private void delete() {
        try {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        } catch (IOException e) {
            LOG.warn("The downloaded version was not deleted", e);
        }
    }
}
