package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.SafeFiles;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Puts a new version next to the running one, and changes the launcher to it in one step. Until then, and if anything
 * interrupts the update, the launcher starts the old version, whose files are complete. They are only deleted when the
 * new version has started.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class PortableUpdate implements PreparedUpdate {

    /**
     * Finds out whether a new version can run on this computer. Tests replace it, because they have no other version.
     */
    @FunctionalInterface
    interface Trial {

        /**
         * @param command prints the version
         */
        void run(List<String> command, String version) throws IOException, InterruptedException, UserException;
    }

    private static final Duration CHECK_LIMIT = Duration.ofSeconds(60);

    private final InstalledCopy copy;
    private final PortableFolder portable;
    private final String version;
    /**
     * The new version.
     */
    private final Path folder;
    private final LauncherConfig config;
    /**
     * Null until the beginning.
     */
    private Relaunch relaunch;

    /**
     * Extracts the new version, and checks that it can run on this computer.
     *
     * @param folder  the result of {@link PortableFolder#prepare}
     * @param archive was already checked
     */
    static PortableUpdate extract(
            InstalledCopy copy,
            PortableFolder portable,
            String version,
            Path folder,
            Path archive,
            Trial trial,
            TransferProgress progress
    ) throws IOException, InterruptedException, UserException {
        if (!Files.isRegularFile(portable.config())) {
            throw new UserException("error.update.format");
        }
        new PortableArchive(folder, List.of(portable.app(), portable.runtime()))
                .extract(archive, copy.type().isWindows(), progress);
        Path original = folder.resolve(portable.app()).resolve("Spawnhelm.cfg");
        if (!Files.isRegularFile(original)
                || !Files.isRegularFile(folder.resolve(portable.app()).resolve(PortableFolder.LIST))) {
            throw new UserException("error.update.format");
        }
        LauncherConfig config = LauncherConfig.relocate(
                Files.readString(original),
                portable.root().relativize(folder),
                portable.app(),
                portable.runtime()
        );
        if (!config.libraries(portable.root()).stream().allMatch(Files::isRegularFile)) {
            throw new UserException("error.update.format");
        }
        trial.run(config.command(portable.root(), "--version"), version);
        return new PortableUpdate(copy, portable, version, folder, config);
    }

    /**
     * Starts the new version only to print its number. This fails if the system is too old for its Java, for example.
     */
    static void check(List<String> command, String version)
            throws IOException, InterruptedException, UserException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        // The libraries of the old version must not get into the new one.
        builder.environment().remove("LD_LIBRARY_PATH");
        Process process = start(builder);
        try {
            process.getOutputStream().close();
            boolean ended = process.waitFor(CHECK_LIMIT.toSeconds(), TimeUnit.SECONDS);
            // The number is short enough to wait in the pipe.
            if (!ended || process.exitValue() != 0
                    || !new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip()
                    .equals(version)) {
                throw new UserException("error.update.check");
            }
        } finally {
            process.destroyForcibly().waitFor();
        }
    }

    private static Process start(ProcessBuilder builder) throws UserException {
        try {
            return builder.start();
        } catch (IOException e) {
            LOG.warn("The Java of the new version does not start", e);
            throw new UserException("error.update.check");
        }
    }

    @Override
    public void begin() throws IOException, InterruptedException, UserException {
        long app = ProcessHandle.current().pid();
        try {
            relaunch = copy.type().isWindows()
                    ? Relaunch.onWindows(app, copy.launcher(), copy.folder(), null, version)
                    : Relaunch.onLinux(app, copy.launcher(), List.of(), () -> false);
        } catch (Relaunch.InstallException e) {
            throw new UserException("error.update.process");
        }
    }

    @Override
    public void finish() throws IOException {
        Files.delete(folder.resolve(PortableFolder.UNFINISHED));
        SafeFiles.write(portable.config(), config.text().getBytes(StandardCharsets.UTF_8));
        LOG.info("The next start uses version {}", version);
    }

    @Override
    public void discard() {
        if (relaunch != null) {
            relaunch.cancel();
        }
        try {
            portable.discard(folder);
        } catch (IOException e) {
            LOG.warn("The downloaded version was not deleted completely", e);
        }
    }
}
