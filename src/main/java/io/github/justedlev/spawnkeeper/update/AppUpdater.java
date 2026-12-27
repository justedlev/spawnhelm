package io.github.justedlev.spawnkeeper.update;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.download.Release;
import io.github.justedlev.spawnkeeper.download.ReleaseCheck;
import io.github.justedlev.spawnkeeper.download.ReleaseDownload;
import io.github.justedlev.spawnkeeper.files.SafeThrowableConverter;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.DoubleConsumer;
import java.util.stream.Stream;

/**
 * Replaces this copy of Spawnkeeper with a newer version. It never begins by itself: the user confirms the download,
 * and then the installation.
 */
@Slf4j
public final class AppUpdater {

    /**
     * Set by {@code packaging/build-installer.sh}. Development builds have no type and cannot be updated.
     */
    private static final String TYPE_PROPERTY = "spawnkeeper.package";
    /**
     * Set by the launcher that jpackage creates.
     */
    private static final String LAUNCHER_PROPERTY = "jpackage.app-path";

    /**
     * Starts a program that goes on after this application has closed.
     */
    public interface Starter {
        void start(ProcessBuilder program) throws IOException;
    }

    /**
     * Follows {@link #prepare}.
     */
    public interface Progress extends DoubleConsumer {

        /**
         * The download is complete, and its files are being unpacked.
         */
        void unpacking();
    }

    @Getter
    private final PackageType type;
    private final Path launcher;
    private final AppImage image;
    private final PortableVersions versions;
    private final ReleaseDownload download;
    private final Starter starter;

    public AppUpdater(PackageType type, Path launcher, ReleaseDownload download, Starter starter) {
        this.type = type;
        this.launcher = launcher;
        this.download = download;
        this.starter = starter;
        image = AppImage.of(launcher, type.isWindows());
        versions = new PortableVersions(image, type.isWindows());
    }

    /**
     * Returns nothing if this copy cannot replace itself: a development build, or a Linux package on a system that
     * cannot ask for the password of an administrator.
     */
    public static Optional<AppUpdater> create(Configuration configuration) {
        String launcher = System.getProperty(LAUNCHER_PROPERTY);
        return Optional.ofNullable(System.getProperty(TYPE_PROPERTY))
                .flatMap(PackageType::of)
                .filter(type -> launcher != null)
                .filter(type -> !needsPassword(type) || program("pkexec").isPresent())
                .map(type -> new AppUpdater(
                        type, Path.of(launcher), new ReleaseDownload(configuration.stallTimeout()),
                        ProcessBuilder::start
                ));
    }

    /**
     * After an update, returns the version that should run now if it is another one than the given version.
     *
     * @param environment the environment variables of this process
     */
    public static Optional<String> failedVersion(Map<String, String> environment, String current) {
        return Optional.ofNullable(environment.get(UpdateHelper.VERSION))
                .filter(ReleaseCheck::isRelease)
                .filter(version -> !version.equals(current))
                .map(version -> {
                    String code = Optional.ofNullable(environment.get(UpdateHelper.CODE))
                            .filter(text -> text.matches("-?\\d{1,10}"))
                            .orElse("unknown");
                    LOG.warn("The update to {} was not installed, exit code: {}", version, code);
                    return version;
                });
    }

    /**
     * Whether the system asks for the password of an administrator during the installation.
     */
    public boolean needsPassword() {
        return needsPassword(type);
    }

    private static boolean needsPassword(PackageType type) {
        return type == PackageType.DEB || type == PackageType.RPM;
    }

    /**
     * The file of a release that can update this copy, or nothing if it is not there yet.
     */
    public Optional<Release.File> fileOf(Release release) {
        return release.file(type.fileName(release.version()));
    }

    /**
     * Downloads and checks a new version, without changing the current one. Interrupting the thread cancels it. After
     * a failure, nothing is left.
     */
    public PreparedUpdate prepare(Release release, Progress progress)
            throws IOException, InterruptedException, UserException {
        Release.File file = fileOf(release).orElseThrow(() -> new UserException("error.update.missing"));
        checkUnused();
        LOG.info("Downloading the update to {}", release.version());
        Path folder = type.isPortable()
                ? versions.createWorkFolder() : Files.createTempDirectory("spawnkeeper-update");
        Prepared update = new Prepared(release.version(), folder.resolve(type.fileName(release.version())));
        boolean ready = false;
        try {
            download.download(file, update.file, progress);
            if (type.isPortable()) {
                progress.unpacking();
                versions.unpack(update.file, release.version());
                Files.delete(update.file);
            }
            ready = true;
            return update;
        } finally {
            if (!ready) {
                update.discard();
            }
        }
    }

    /**
     * Deletes what is left of older versions of the portable version. Does nothing for the others, whose installer
     * does this.
     *
     * @param javaPrograms the Java programs that servers use
     */
    public void cleanUp(List<String> javaPrograms) {
        if (!type.isPortable()) {
            return;
        }
        try {
            versions.cleanUp(
                    Path.of(System.getProperty("java.home")),
                    javaPrograms.stream().flatMap(program -> Programs.path(program).stream()).toList()
            );
        } catch (IOException e) {
            LOG.warn("Files of an older version were not deleted: {}", SafeThrowableConverter.describe(e));
        }
    }

    /**
     * An installer would close or break a program that uses the included Java. The portable version leaves its files
     * where they are.
     */
    private void checkUnused() throws UserException {
        if (!type.isPortable() && Programs.isUsedByOthers(image.root())) {
            throw new UserException("error.update.in-use");
        }
    }

    private static Optional<Path> program(String name) {
        return Programs.find(name, System.getenv("PATH"));
    }

    /**
     * The command that installs a Linux package. Package managers also install missing dependencies, which the other
     * programs only report.
     */
    static List<String> installCommand(PackageType type, String file, List<String> available) {
        List<List<String>> commands = switch (type) {
            case DEB -> List.of(
                    // Another program, such as the automatic updates of the system, can be installing something.
                    List.of("apt-get", "-o", "DPkg::Lock::Timeout=60", "install", "-y", file),
                    List.of("dpkg", "-i", file)
            );
            case RPM -> List.of(
                    List.of("dnf", "install", "-y", file),
                    List.of("zypper", "--non-interactive", "install", "--allow-unsigned-rpm", file),
                    List.of("rpm", "-U", file)
            );
            default -> List.of();
        };
        return commands.stream()
                .filter(command -> available.contains(command.getFirst()))
                .findFirst()
                .map(command -> Stream.concat(Stream.of("pkexec"), command.stream()).toList())
                .orElse(List.of());
    }

    @RequiredArgsConstructor
    private final class Prepared implements PreparedUpdate {

        private final String version;
        /**
         * The downloaded file. For the portable version, it has already been unpacked and deleted.
         */
        private final Path file;

        @Override
        public String version() {
            return version;
        }

        @Override
        public boolean install() throws IOException, InterruptedException, UserException {
            // Again, because the servers may have needed a while to stop.
            checkUnused();
            LOG.info("Installing the update to {}", version);
            if (type.isPortable()) {
                versions.activate();
                try {
                    startHelper(null, List.of());
                    return true;
                } catch (IOException e) {
                    LOG.warn("The application cannot start again by itself: {}", SafeThrowableConverter.describe(e));
                    return false;
                }
            }
            startHelper(file, needsPassword() ? linuxCommand() : List.of());
            return true;
        }

        private List<String> linuxCommand() throws UserException {
            List<String> available = Stream.of("apt-get", "dpkg", "dnf", "zypper", "rpm")
                    .filter(name -> program(name).isPresent())
                    .toList();
            List<String> command = installCommand(type, file.toString(), available);
            if (command.isEmpty()) {
                throw new UserException("error.update.installer");
            }
            return command;
        }

        private void startHelper(Path installer, List<String> command) throws IOException {
            starter.start(UpdateHelper.create(
                    type.isWindows(), ProcessHandle.current().pid(), launcher, version, installer, command
            ));
        }

        @Override
        public void discard() {
            try {
                if (type.isPortable()) {
                    versions.discard(version);
                } else {
                    PortableVersions.delete(file.getParent());
                }
            } catch (IOException e) {
                LOG.warn("The files of the update were not deleted: {}", SafeThrowableConverter.describe(e));
            }
        }
    }
}
