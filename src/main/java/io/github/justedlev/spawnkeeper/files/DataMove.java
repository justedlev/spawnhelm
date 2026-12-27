package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.UserException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Brings the files of an installed version to their places: at the first start after an update from version 1.2.0 or
 * earlier, and when the installation folder has become writable or read-only. Afterwards, it removes what is left of
 * the older version.
 *
 * <p>A file is copied, the copy is checked, and only then the original is deleted. A start that is interrupted at any
 * point therefore leaves the original, or two equal files, and the next one continues.
 */
@Slf4j
@RequiredArgsConstructor
final class DataMove {

    /**
     * Without them, the list of servers would be empty or the automatic backups would stop, so nothing continues if
     * they cannot be moved. Settings of backups without a server are ignored, so they come first.
     */
    private static final List<String> SERVER_FILES = List.of(AppStorage.BACKUPS, AppStorage.SERVERS);

    /**
     * The folder of version 1.2.0 and earlier.
     */
    private final Path old;
    private final Path data;
    /**
     * The installation folder, or null if there is none.
     */
    private final Path installation;
    /**
     * Tests replace it to simulate failures.
     */
    private final SafeFiles.Replacement replacement;
    private final List<String> notes = new ArrayList<>();

    /**
     * What the user may want to know later, for the log. It is not open yet, because it is in a reserved folder too.
     */
    List<String> notes() {
        return List.copyOf(notes);
    }

    /**
     * Call it while the data folder is reserved.
     *
     * @return the folder for the settings
     * @throws UserException if a file cannot be moved. The application must not start then: it would show an empty list
     */
    Path run() throws UserException {
        Path settings = hasOldFiles() ? moveOldFiles() : moveSettings();
        deleteOldLogs();
        deleteOldFolder();
        return settings;
    }

    private Path moveOldFiles() throws UserException {
        // An older version only knows the lock in its own folder.
        try (DataLock lock = DataLock.take(old)) {
            moveServerFiles();
            Path settings = moveSettings();
            // The lock of the new folder protects the data now. Older versions create the file again.
            deleteLock();
            return settings;
        }
    }

    /**
     * Returns the file in the first folder that has one with this name. The folders can be null.
     */
    static Optional<Path> find(String name, Path... folders) {
        return Stream.of(folders)
                .filter(Objects::nonNull)
                .map(folder -> folder.resolve(name))
                .filter(DataMove::exists)
                .findFirst();
    }

    /**
     * True also if the file system does not tell, or for a link to a drive that is not connected. Reading the file then
     * fails, instead of counting as an empty list.
     */
    static boolean exists(Path file) {
        return !Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * The old folder can be a link to the new one. Its files must not be deleted then.
     */
    private boolean hasOldFiles() {
        return !isSame(old, data) && Stream.concat(AppStorage.FILES.stream(), Stream.of(DataLock.FILE))
                .anyMatch(name -> exists(old.resolve(name)));
    }

    private void moveServerFiles() throws UserException {
        List<String> found = SERVER_FILES.stream()
                .filter(name -> exists(old.resolve(name)) && !isSame(old.resolve(name), data.resolve(name)))
                .toList();
        // All of them are compared first, so a conflict changes nothing.
        for (String name : found) {
            Path from = old.resolve(name);
            Path to = data.resolve(name);
            try {
                if (exists(to) && !hasSameContent(from, to)) {
                    throw new UserException("error.data.twice", from, to);
                }
            } catch (IOException e) {
                throw notMoved(from, data, e);
            }
        }
        for (String name : found) {
            Path from = old.resolve(name);
            try {
                copy(from, data.resolve(name));
                Files.delete(from);
            } catch (IOException e) {
                throw notMoved(from, data, e);
            }
        }
    }

    private Path moveSettings() throws UserException {
        if (installation != null && isWritable(installation)) {
            try {
                for (String name : AppStorage.SETTINGS_FILES) {
                    moveSettings(name, installation);
                }
                return installation;
            } catch (IOException e) {
                notes.add("The settings cannot be moved to the installation folder: "
                        + SafeThrowableConverter.describe(e));
            }
        }
        for (String name : AppStorage.SETTINGS_FILES) {
            try {
                moveSettings(name, data);
            } catch (IOException e) {
                throw notMoved(findSettings(name, data).orElse(data.resolve(name)), data, e);
            }
        }
        return data;
    }

    private void moveSettings(String name, Path target) throws IOException {
        Optional<Path> found = findSettings(name, target);
        if (found.isEmpty()) {
            return;
        }
        Path from = found.get();
        Path to = target.resolve(name);
        // Also if nothing has to be moved: settings that cannot be read are no reason to keep this folder.
        byte[] content = Files.readAllBytes(from);
        if (!isSame(from, to)) {
            if (exists(to) && !hasSameContent(from, to)) {
                SafeFiles.write(target.resolve(name + ".old"), Files.readAllBytes(to), replacement);
                notes.add("Replaced " + name + " in the installation folder with the one from the data folder");
                SafeFiles.write(to, content, replacement);
            }
            copy(from, to);
            if (from.equals(data.resolve(name))) {
                // Must not stay, because it would count first at the next start.
                Files.delete(from);
            }
        }
        cleanUp(old.resolve(name), to);
    }

    /**
     * Deletes the settings of an older version if they are not different. A failure does not matter, because the
     * current settings count first.
     */
    private void cleanUp(Path unused, Path current) {
        if (!exists(unused) || isSame(unused, current)) {
            return;
        }
        try {
            if (hasSameContent(unused, current)) {
                Files.delete(unused);
            } else {
                notes.add("The older version has its own " + unused.getFileName() + ", which is not used");
            }
        } catch (IOException e) {
            notes.add("A file of the older version was not deleted: " + SafeThrowableConverter.describe(e));
        }
    }

    /**
     * The file with the current settings. The one in the data folder counts first: it is only there if the installation
     * folder could not be used, or if the user has just put it there.
     *
     * <p>In an installation folder that only an administrator can change, the settings are not those of this user, so
     * they count last.
     */
    private Optional<Path> findSettings(String name, Path target) {
        return target.equals(installation)
                ? find(name, data, installation, old)
                : find(name, data, old).or(() -> find(name, installation).filter(Files::isReadable));
    }

    /**
     * Afterwards, the copy is on the disk and equal to the original.
     */
    private void copy(Path from, Path to) throws IOException {
        if (!exists(to)) {
            SafeFiles.write(to, Files.readAllBytes(from), replacement);
        }
        if (!hasSameContent(from, to)) {
            throw new IOException("The copy is different");
        }
        SafeFiles.syncDirectory(to.getParent());
    }

    private void deleteLock() {
        try {
            Files.deleteIfExists(old.resolve(DataLock.FILE));
        } catch (IOException e) {
            notes.add("The lock file of the older version was not deleted: " + SafeThrowableConverter.describe(e));
        }
    }

    /**
     * Nothing here may stop the start, because the data is already in its new place.
     */
    private void deleteOldLogs() {
        if (!LogFolder.hasOldFiles(old)) {
            return;
        }
        if (isSame(old, data)) {
            // Already reserved, and a second lock on the same file would fail.
            notes.addAll(LogFolder.deleteOldFiles(old));
            return;
        }
        try (DataLock lock = DataLock.take(old)) {
            notes.addAll(LogFolder.deleteOldFiles(old));
            deleteLock();
        } catch (UserException e) {
            notes.add("The log files of the older version were not deleted: " + SafeThrowableConverter.describe(e));
        }
    }

    /**
     * Only if it is empty. The lock must be released before, because Windows can keep a deleted file until it is
     * closed. A link stays, because the user has created it: deleting it would work even if the folder is not empty.
     */
    private void deleteOldFolder() {
        try {
            if (FileTree.isRealDirectory(old) && !isSame(old, data)) {
                Files.delete(old);
            }
        } catch (NoSuchFileException | DirectoryNotEmptyException e) {
            // There is nothing to delete, or the user or an older version still has files there.
        } catch (IOException e) {
            notes.add("The folder of the older version was not deleted: " + SafeThrowableConverter.describe(e));
        }
    }

    private static UserException notMoved(Path file, Path target, IOException reason) {
        LOG.error("The data was not moved: {}", SafeThrowableConverter.describe(reason));
        return new UserException("error.data.move", file, target);
    }

    private static boolean hasSameContent(Path first, Path second) throws IOException {
        return Arrays.equals(Files.readAllBytes(first), Files.readAllBytes(second));
    }

    /**
     * Two names of the same file or folder, for example because one is a link to the other.
     */
    static boolean isSame(Path first, Path second) {
        try {
            return Files.isSameFile(first, second);
        } catch (IOException e) {
            // One of them is missing.
            return first.equals(second);
        }
    }

    /**
     * Creates a file, because Files.isWritable is not reliable for folders on Windows.
     */
    static void checkWritable(Path folder) throws IOException {
        Files.delete(Files.createTempFile(folder, "check", ".tmp"));
    }

    private static boolean isWritable(Path folder) {
        try {
            checkWritable(folder);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
