package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Takes over the data of older versions. Version 1.2.1 kept it in {@code .spawnhelm} in the home folder. Version 1.2.0
 * and earlier, when the application was called Spawnkeeper, kept it in {@code .spawnkeeper}. Do not change the old
 * names here.
 *
 * <p>Each file is copied, the copy is checked, and only then the original is deleted. An interruption therefore leaves
 * the original or two equal files, and the next start continues.
 */
@Slf4j
@RequiredArgsConstructor
final class OldData {

    static final String DIRECTORY = ".spawnhelm";
    static final String SPAWNKEEPER_DIRECTORY = ".spawnkeeper";
    static final String SERVERS_DIRECTORY = "Spawnkeeper";
    private static final String CONFIGURATION = "spawnkeeper.properties";
    private static final String LOCK = "spawnkeeper.lock";
    /**
     * Until version 1.2.1, the log files had these names, first with the old name of the application.
     */
    private static final Pattern LOG_FILE = Pattern.compile(
            "spawn(keeper|helm)\\.\\d+\\.log",
            Pattern.CASE_INSENSITIVE
    );

    private final Path home;
    private final Path current;
    /**
     * Tests replace it to simulate failures.
     */
    private final SafeFiles.Replacement replacement;
    private final List<String> notes = new ArrayList<>();

    private record OldFile(Path from, Path to) {
    }

    /**
     * Call it while the current data folder is locked.
     *
     * @return notes for the log. They contain no paths, because users share the log
     * @throws UserException if a file was not moved. Nothing may be loaded then, because the list could be empty
     */
    List<String> move() throws UserException {
        moveFrom(home.resolve(DIRECTORY), AppStorage.LOCK, "error.already-open");
        Path spawnkeeper = home.resolve(SPAWNKEEPER_DIRECTORY);
        if (!AppStorage.exists(current.resolve(AppStorage.SERVERS)) || hasCurrentList(spawnkeeper)) {
            moveFrom(spawnkeeper, LOCK, "error.data.old-open");
        } else if (AppStorage.exists(spawnkeeper.resolve(AppStorage.SERVERS))) {
            // Spawnkeeper was opened again after the update to Spawnhelm. Version 1.2.1 did not use this list either.
            notes.add("The list of servers in " + SPAWNKEEPER_DIRECTORY + " is not used, because there is a newer one");
        }
        return List.copyOf(notes);
    }

    /**
     * Whether a move was interrupted right before its last step.
     */
    private boolean hasCurrentList(Path old) {
        try {
            return hasSameContent(old.resolve(AppStorage.SERVERS), current.resolve(AppStorage.SERVERS));
        } catch (IOException e) {
            // Usually there is no old list. Otherwise it stays where it is.
            return false;
        }
    }

    private void moveFrom(Path old, String lockName, String openKey) throws UserException {
        if (!AppStorage.exists(old)) {
            return;
        }
        // For example a link to a drive that is not connected. The list of servers can be there.
        if (!Files.isDirectory(old)) {
            throw new UserException("error.data.move", old, current);
        }
        try {
            // One of them can be a link to the other. Deleting the original would then delete the only file.
            if (AppStorage.exists(current) && Files.isSameFile(old, current)) {
                return;
            }
            List<OldFile> files = files(old);
            if (files.isEmpty()) {
                return;
            }
            // The old version only knows the lock in its own folder.
            try (FileChannel channel = lock(old.resolve(lockName), new UserException(openKey, old))) {
                for (OldFile file : files) {
                    checkConflict(file);
                }
                for (OldFile file : files) {
                    move(file);
                }
            }
        } catch (IOException e) {
            LOG.error("The data of an older version was not moved", e);
            throw new UserException("error.data.move", old, current);
        }
        deleteRest(old, lockName);
    }

    /**
     * The list of servers comes last. As long as it is in the old folder, the other files there belong to it.
     */
    private List<OldFile> files(Path old) throws IOException {
        List<OldFile> files = new ArrayList<>();
        for (OldFile file : List.of(
                file(old, AppStorage.SETTINGS, AppStorage.SETTINGS),
                file(old, Configuration.FILE, Configuration.FILE),
                file(old, CONFIGURATION, Configuration.FILE),
                file(old, AppStorage.BACKUPS, AppStorage.BACKUPS),
                file(old, AppStorage.SERVERS, AppStorage.SERVERS)
        )) {
            boolean linked = AppStorage.exists(file.to()) && AppStorage.exists(file.from())
                    && Files.isSameFile(file.from(), file.to());
            if (AppStorage.exists(file.from()) && !linked) {
                files.add(file);
            }
        }
        return files;
    }

    private OldFile file(Path old, String from, String to) {
        return new OldFile(old.resolve(from), current.resolve(to));
    }

    /**
     * Two different lists stop the start before anything has changed, because only the user knows which one to keep.
     */
    private void checkConflict(OldFile file) throws IOException, UserException {
        if (AppStorage.exists(file.to()) && !hasSameContent(file.from(), file.to()) && !isUnused(file)) {
            throw new UserException("error.data.twice", file.from(), file.to());
        }
    }

    /**
     * Whether the current file counts although it is different. This is so for all settings, and for backups if there
     * is a current list of servers. An interrupted move cannot leave them, because the list comes last.
     */
    private boolean isUnused(OldFile file) {
        String name = file.to().getFileName().toString();
        return switch (name) {
            case AppStorage.SERVERS -> false;
            case AppStorage.BACKUPS -> AppStorage.exists(current.resolve(AppStorage.SERVERS));
            default -> true;
        };
    }

    private void move(OldFile file) throws IOException {
        if (!AppStorage.exists(file.to())) {
            SafeFiles.write(file.to(), Files.readAllBytes(file.from()), replacement);
            if (!hasSameContent(file.from(), file.to())) {
                // Otherwise the next start would find two different files.
                Files.delete(file.to());
                throw new IOException("The copy is different");
            }
        } else if (!hasSameContent(file.from(), file.to())) {
            notes.add("An older version has a different " + file.from().getFileName() + ", which is not used");
            return;
        }
        // Must not stay: this version changes the copy, and the next start would then find two different files.
        Files.delete(file.from());
    }

    private static boolean hasSameContent(Path first, Path second) throws IOException {
        return Arrays.equals(Files.readAllBytes(first), Files.readAllBytes(second));
    }

    /**
     * Holds the lock until the channel is closed. Some network drives do not support locks, and the old version starts
     * there too, so the data is moved without one.
     */
    private static FileChannel lock(Path file, UserException open) throws IOException, UserException {
        FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        boolean locked;
        try {
            locked = channel.tryLock() != null;
        } catch (OverlappingFileLockException e) {
            locked = false;
        } catch (IOException e) {
            locked = true;
        }
        if (!locked) {
            channel.close();
            throw open;
        }
        return channel;
    }

    /**
     * Deletes the lock file and the folder if nothing else is in it. A failure does not matter, because the data is
     * already in its new place.
     */
    private void deleteRest(Path old, String lockName) {
        try {
            Files.deleteIfExists(old.resolve(lockName));
            // The user has created a link for a reason, and deleting it would work even if the folder has files.
            if (FileTree.isRealDirectory(old)) {
                Files.delete(old);
            }
        } catch (DirectoryNotEmptyException | NoSuchFileException e) {
            // Log files, unused settings, or files of the user stay.
        } catch (IOException e) {
            LOG.warn("The data folder of an older version was not deleted", e);
        }
    }

    /**
     * Whether an older version used this name for a file in the data folder, where it may still be.
     */
    static boolean isFile(String name) {
        return Stream.of(CONFIGURATION, LOCK).anyMatch(name::equalsIgnoreCase) || LOG_FILE.matcher(name).matches();
    }

    /**
     * Gives the technical settings of the user their new name. This is for the portable version, whose users move
     * the folder themselves.
     */
    static void renameConfiguration(Path directory) throws UserException {
        Path old = directory.resolve(CONFIGURATION);
        Path current = directory.resolve(Configuration.FILE);
        if (!Files.exists(old) || Files.exists(current)) {
            return;
        }
        try {
            Files.move(old, current, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UserException("error.data.move-file", old, current);
        }
    }
}
