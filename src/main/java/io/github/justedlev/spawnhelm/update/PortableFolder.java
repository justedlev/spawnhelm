package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.files.ServerFiles;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The folder of the portable version. The first version in it has its files where the archive has them. Each update
 * puts its files into a folder of its own in {@code versions}, and the launcher starts the one that
 * {@link LauncherConfig} names.
 *
 * <p>Files are only deleted if they belong to a version that is not used anymore. Everything else in the folder stays,
 * because it belongs to the user.
 */
@Slf4j
final class PortableFolder {

    static final String VERSIONS = "versions";
    /**
     * Lists the files of a version. {@code packaging/build-installer.sh} creates it.
     */
    static final String LIST = "portable-files.txt";
    /**
     * Marks a new version that has never been used, so everything around this file can be deleted.
     */
    static final String UNFINISHED = "unfinished-update";
    private static final Pattern VERSION_FOLDER = Pattern.compile("\\d+\\.\\d+\\.\\d+(-\\d+)?");
    private static final int MAX_FOLDERS = 100;

    private final Path root;
    /**
     * Relative to the folder of a version.
     */
    private final Path app;
    private final Path runtime;
    /**
     * Relative to the root folder.
     */
    private final Path config;
    /**
     * The new version that is being prepared, or null.
     */
    private Path prepared;

    PortableFolder(InstalledCopy copy) {
        root = copy.folder();
        Path files = copy.type().isWindows() ? Path.of("") : Path.of("lib");
        app = files.resolve("app");
        runtime = files.resolve("runtime");
        config = app.resolve(copy.launcher().getFileName().toString().replaceFirst("(?i)\\.exe$", "") + ".cfg");
    }

    Path root() {
        return root;
    }

    Path app() {
        return app;
    }

    Path runtime() {
        return runtime;
    }

    /**
     * Tells the launcher which version to start.
     */
    Path config() {
        return root.resolve(config);
    }

    /**
     * Creates an empty folder for a new version. The user could have a folder with the same name.
     */
    synchronized Path prepare(String version) throws IOException {
        Path versions = Files.createDirectories(root.resolve(VERSIONS));
        for (int i = 1; i <= MAX_FOLDERS; i++) {
            Path folder = versions.resolve(i == 1 ? version : version + "-" + i);
            try {
                Files.createDirectory(folder);
            } catch (FileAlreadyExistsException e) {
                continue;
            }
            prepared = folder;
            Files.createFile(folder.resolve(UNFINISHED));
            return folder;
        }
        throw new FileAlreadyExistsException(versions.toString());
    }

    /**
     * Deletes a new version that was not used.
     */
    synchronized void discard(Path folder) throws IOException {
        if (Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            ServerFiles.discard(folder);
            Files.delete(folder);
        }
        deleteEmpty(root.resolve(VERSIONS));
        prepared = null;
    }

    /**
     * Deletes the files of versions that are not used anymore, and what an interrupted update has left. Whatever cannot
     * be deleted now is left to the next start.
     *
     * @param java     the Java that runs this application
     * @param programs the Java programs of the servers. A version stays as long as a server needs its Java.
     */
    synchronized void deleteOldVersions(Path java, Collection<Path> programs) throws IOException {
        Path running = findVersion(java);
        if (running == null) {
            // Without knowing which version is running, its files could be deleted.
            LOG.warn("The Java of this version is not in its folder, so old versions stay");
            return;
        }
        for (Path version : versions()) {
            if (version.equals(running)) {
                // The application may have ended between the last two steps of the update.
                Files.deleteIfExists(version.resolve(UNFINISHED));
            } else if (!version.equals(prepared) && !isUsed(version, programs)) {
                if (Files.exists(version.resolve(UNFINISHED))) {
                    discard(version);
                } else {
                    deleteFiles(version);
                }
            }
        }
        if (!running.equals(root) && !isUsed(root.resolve(runtime), programs)) {
            deleteFiles(root);
        }
        deleteEmpty(root.resolve(VERSIONS));
    }

    /**
     * Returns the folder of the version that a Java belongs to, or null.
     */
    private Path findVersion(Path java) throws IOException {
        for (Path version : Stream.concat(versions().stream(), Stream.of(root)).toList()) {
            Path folder = version.resolve(runtime);
            if (Files.isDirectory(folder) && java.toRealPath().startsWith(folder.toRealPath())) {
                return version;
            }
        }
        return null;
    }

    private static boolean isUsed(Path folder, Collection<Path> programs) {
        return programs.stream().anyMatch(program -> program.startsWith(folder))
                || InstalledCopy.isUsedByOthers(folder);
    }

    private List<Path> versions() throws IOException {
        Path versions = root.resolve(VERSIONS);
        if (!Files.isDirectory(versions, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (Stream<Path> folders = Files.list(versions)) {
            return folders
                    .filter(folder -> VERSION_FOLDER.matcher(folder.getFileName().toString()).matches())
                    .filter(folder -> Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
                    .toList();
        }
    }

    /**
     * Deletes the files that came with a version. The list is the last one, so that an interruption can be continued.
     */
    private void deleteFiles(Path version) throws IOException {
        Path list = version.resolve(app).resolve(LIST);
        if (!Files.isRegularFile(list)) {
            return;
        }
        List<Path> files = Files.readAllLines(list).stream()
                .map(line -> version.resolve(line).normalize())
                .filter(file -> file.startsWith(version.resolve(app)) || file.startsWith(version.resolve(runtime)))
                .filter(file -> !file.equals(config()) && !file.equals(list))
                .toList();
        for (Path file : files) {
            // A link is deleted itself, but folders behind links belong to the user.
            if (isInRealFolder(file, version)) {
                Files.deleteIfExists(file);
            }
        }
        List<Path> folders = files.stream()
                .flatMap(file -> Stream.iterate(file.getParent(), folder -> !folder.equals(version), Path::getParent))
                .distinct()
                .sorted(Comparator.comparing(Path::getNameCount).reversed())
                .toList();
        Files.delete(list);
        for (Path folder : folders) {
            deleteEmpty(folder);
        }
        if (!version.equals(root)) {
            deleteEmpty(version);
        }
        LOG.info("The files of a version that is not used anymore were deleted");
    }

    private static boolean isInRealFolder(Path file, Path version) {
        return Stream.iterate(file.getParent(), folder -> !folder.equals(version), Path::getParent)
                .allMatch(folder -> Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS));
    }

    private static void deleteEmpty(Path folder) throws IOException {
        try {
            if (Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
                Files.delete(folder);
            }
        } catch (DirectoryNotEmptyException | NoSuchFileException e) {
            // Something of the user is in it.
        }
    }
}
