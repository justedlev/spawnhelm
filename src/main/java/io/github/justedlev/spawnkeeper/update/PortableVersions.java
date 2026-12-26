package io.github.justedlev.spawnkeeper.update;

import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.NewFolder;
import io.github.justedlev.spawnkeeper.files.SafeThrowableConverter;
import io.github.justedlev.spawnkeeper.files.ServerFiles;
import io.github.justedlev.spawnkeeper.files.ZipFolders;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipInputStream;

/**
 * The program files of the portable version. A new version gets a folder of its own next to the old files, and the
 * launcher keeps starting the old ones until its configuration is replaced in a single step. Therefore, a version that
 * starts is always there, whenever the update is interrupted.
 *
 * <p>Nothing outside the folder {@code app} and the included Java is changed.
 */
@Slf4j
final class PortableVersions {

    private static final String APP = "$APPDIR";
    private static final String RUNTIME = "app.runtime=";
    private static final String CLASS_PATH = "app.classpath=";
    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");
    private static final Pattern ACTIVE = Pattern.compile(
            Pattern.quote(RUNTIME + APP) + "[/\\\\](" + VERSION + ")[/\\\\]runtime"
    );
    /**
     * What {@code packaging/build-installer.sh} puts into the folder {@code app}. Anything else there stays.
     */
    private static final Pattern ORIGINAL = Pattern.compile("spawnkeeper-.+\\.jar|lib|licenses|LICENSE|NOTICE");

    private final AppImage image;
    private final boolean windows;
    /**
     * For unfinished work. Only this class uses it, so everything in it can be deleted.
     */
    private final Path work;

    PortableVersions(AppImage image, boolean windows) {
        this.image = image;
        this.windows = windows;
        work = image.app().resolve("update");
    }

    /**
     * Returns an empty folder for the download, on the same drive as the application.
     */
    Path createWorkFolder() throws IOException {
        delete(work);
        return Files.createDirectory(work);
    }

    /**
     * Puts the files of a new version next to the current ones, which are still used.
     */
    void unpack(Path archive, String version) throws IOException, InterruptedException, UserException {
        Path unpacked = Files.createDirectory(work.resolve("new"));
        if (windows) {
            unzip(archive, unpacked);
        } else {
            // The tar program is part of every Linux system, and Java cannot read these archives.
            run(List.of("tar", "-xzf", archive.toString(), "-C", unpacked.toString(), "--strip-components=1"));
        }
        AppImage next = AppImage.in(unpacked, windows);
        checkComplete(next);
        List<String> configuration = Files.readAllLines(next.configuration());
        Path folder = Files.createDirectory(work.resolve(version));
        Path target = image.app().resolve(version);
        // Left there by an update that was interrupted before the switch.
        delete(target);
        // Windows can refuse to move new files for a moment, while a virus scanner reads them.
        NewFolder.retry(() -> moveIfExists(next.app(), folder.resolve("app")));
        NewFolder.retry(() -> moveIfExists(next.runtime(), folder.resolve("runtime")));
        saveToDisk(folder);
        NewFolder.retry(() -> moveIfExists(folder, target));
        Files.write(nextConfiguration(), configurationFor(version, configuration));
        saveToDisk(nextConfiguration());
    }

    /**
     * Makes the launcher start the version that was unpacked before.
     */
    void activate() throws IOException, InterruptedException {
        // In one step, so the launcher finds either the old or the new configuration.
        NewFolder.retry(() -> Files.move(
                nextConfiguration(), image.configuration(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
        ));
    }

    /**
     * Deletes a version that was unpacked but not activated.
     */
    void discard(String version) throws IOException {
        if (activeVersion().filter(version::equals).isEmpty()) {
            delete(image.app().resolve(version));
        }
        delete(work);
    }

    /**
     * Deletes the files of other versions, after a new one has started, and of unfinished updates. What cannot be
     * deleted is left for the next time.
     *
     * @param running the folder of the Java that runs this application
     * @param keep    programs that servers use. The Java they belong to stays.
     */
    void cleanUp(Path running, List<Path> keep) throws IOException {
        delete(work);
        Optional<String> active = activeVersion();
        Path runtime = active.map(version -> image.app().resolve(version).resolve("runtime")).orElse(image.runtime());
        if (!running.startsWith(runtime)) {
            return;
        }
        List<Path> old = Stream.concat(
                children(image.app()).stream()
                        .filter(path -> isOld(path.getFileName().toString(), active.orElse(null))),
                Stream.of(image.runtime()).filter(path -> active.isPresent() && Files.exists(path))
        ).toList();
        for (Path path : old) {
            if (keep.stream().anyMatch(program -> program.startsWith(path)) || Programs.isUsedByOthers(path)) {
                LOG.info("Files of an older version are still used and stay");
            } else {
                remove(path);
            }
        }
        delete(work);
    }

    /**
     * @param active null while the original files are used, which are not in a folder of a version
     */
    private static boolean isOld(String name, String active) {
        return VERSION.matcher(name).matches() && !name.equals(active)
                || active != null && ORIGINAL.matcher(name).matches();
    }

    private void remove(Path path) throws IOException {
        Files.createDirectories(work);
        Path moved = work.resolve(path.getFileName());
        try {
            // Windows refuses this if a file in it is used, so a folder is never deleted halfway.
            Files.move(path, moved);
        } catch (IOException e) {
            LOG.info("Files of an older version were not deleted: {}", SafeThrowableConverter.describe(e));
            return;
        }
        delete(moved);
        LOG.info("Deleted files of an older version");
    }

    private Path nextConfiguration() {
        return work.resolve("Spawnkeeper.cfg");
    }

    /**
     * The version whose folder the launcher uses, or nothing for the original files.
     */
    private Optional<String> activeVersion() throws IOException {
        return Files.readAllLines(image.configuration()).stream()
                .map(ACTIVE::matcher)
                .filter(Matcher::matches)
                .map(matcher -> matcher.group(1))
                .findFirst();
    }

    /**
     * Points the configuration of a new version to its folder. Other paths, such as those of the user's data, are
     * relative to the folder of the launcher, which stays the same.
     */
    static List<String> configurationFor(String version, List<String> lines) {
        // The Windows launcher cannot load Java from a path with slashes.
        String folder = APP + File.separator + version + File.separator;
        return lines.stream()
                .filter(line -> !line.startsWith(RUNTIME))
                .map(line -> line.replace(APP, folder + "app"))
                .flatMap(line -> line.equals("[Application]")
                        ? Stream.of(line, RUNTIME + folder + "runtime") : Stream.of(line))
                .toList();
    }

    private void checkComplete(AppImage next) throws IOException, UserException {
        Path java = next.runtime().resolve(windows ? "bin/jli.dll" : "lib/libjli.so");
        if (!Files.isRegularFile(next.configuration()) || !Files.isRegularFile(java)) {
            throw new UserException("error.update.incomplete");
        }
        List<String> lines = Files.readAllLines(next.configuration());
        List<String> jars = lines.stream()
                .filter(line -> line.startsWith(CLASS_PATH + APP))
                .map(line -> line.substring((CLASS_PATH + APP).length() + 1).replace('\\', '/'))
                .toList();
        if (jars.isEmpty() || !lines.contains("[Application]")
                || !jars.stream().allMatch(jar -> Files.isRegularFile(next.app().resolve(jar)))) {
            throw new UserException("error.update.incomplete");
        }
    }

    private static void unzip(Path archive, Path target) throws IOException, UserException {
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
            ZipFolders.extract(
                    zip, target, "Spawnkeeper/", bytes -> {
                        if (Thread.interrupted()) {
                            throw new InterruptedIOException("Unpacking was stopped");
                        }
                    }
            );
        }
    }

    private static void run(List<String> command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        try {
            if (process.waitFor() != 0) {
                throw new IOException("The archive could not be unpacked, error: " + process.exitValue());
            }
        } finally {
            // Only has an effect if this thread was interrupted. The files are deleted next, so it must have ended.
            process.destroyForcibly().onExit().join();
        }
    }

    /**
     * Can be repeated after a failure.
     */
    private static void moveIfExists(Path source, Path target) throws IOException {
        if (Files.exists(source) || !Files.exists(target)) {
            Files.move(source, target);
        }
    }

    /**
     * Waits until the files are really written. Otherwise, a power failure after the switch could leave a new version
     * with empty files.
     */
    private void saveToDisk(Path path) throws IOException {
        List<Path> files;
        try (Stream<Path> found = Files.walk(path)) {
            files = found.filter(Files::isRegularFile).toList();
        }
        // Windows needs the permission to write for this, and some files on Linux are read-only.
        StandardOpenOption mode = windows ? StandardOpenOption.WRITE : StandardOpenOption.READ;
        for (Path file : files) {
            try (FileChannel channel = FileChannel.open(file, mode)) {
                channel.force(true);
            }
        }
    }

    private static List<Path> children(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    static void delete(Path path) throws IOException {
        if (Files.isDirectory(path)) {
            ServerFiles.discard(path);
        }
        Files.deleteIfExists(path);
    }
}
