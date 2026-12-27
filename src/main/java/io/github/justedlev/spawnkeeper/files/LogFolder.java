package io.github.justedlev.spawnkeeper.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Finds a folder for the log files that belongs only to Spawnkeeper, and deletes the log files of older versions.
 *
 * <p>The log writes to existing files and deletes old ones by their names. Minecraft uses similar names, so a folder of
 * the user, such as a server with the name {@code logs}, must never get the log.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class LogFolder {

    /**
     * The second one is only for users who already have something else with the first name.
     */
    private static final List<String> NAMES = List.of("logs", "spawnkeeper-logs");
    /**
     * An empty file that shows that Spawnkeeper has created the folder, or found it empty. The names of the files do
     * not show it, because the user can choose them.
     */
    static final String MARK = ".spawnkeeper-logs";
    /**
     * What version 1.2.0 and earlier could write: from 1 to 20 files, and a lock that stays after a crash.
     */
    private static final List<String> OLD_FILES = Stream.concat(
                    IntStream.range(0, 20).mapToObj(number -> "spawnkeeper." + number + ".log"),
                    Stream.of("spawnkeeper.0.log.lck")
            )
            .toList();

    /**
     * Windows does not distinguish upper and lower case.
     */
    static boolean isName(String name) {
        return NAMES.stream().anyMatch(name::equalsIgnoreCase);
    }

    /**
     * Creates the folder if it does not exist. Call it while the data is reserved.
     *
     * @param used whether the user has something else in this folder, also if the folder is empty or missing
     * @throws IOException if no folder can be used, with the reason for the first one
     */
    static Path prepare(Path data, Predicate<Path> used) throws IOException {
        IOException problem = null;
        for (String name : NAMES) {
            Path folder = data.resolve(name);
            try {
                if (used.test(folder)) {
                    throw new FileAlreadyExistsException(folder.toString());
                }
                claim(folder);
                return folder;
            } catch (IOException e) {
                if (problem == null) {
                    problem = e;
                } else {
                    problem.addSuppressed(e);
                }
            }
        }
        throw problem;
    }

    private static void claim(Path folder) throws IOException {
        Files.createDirectories(folder);
        Path mark = folder.resolve(MARK);
        if (Files.isRegularFile(mark)) {
            return;
        }
        if (!FileTree.children(folder).isEmpty()) {
            throw new DirectoryNotEmptyException(folder.toString());
        }
        Files.createFile(mark);
    }

    static boolean hasOldFiles(Path folder) {
        return OLD_FILES.stream().map(folder::resolve).anyMatch(LogFolder::isFile);
    }

    /**
     * Deletes the log files of version 1.2.0 and earlier, which wrote them next to the data. Call it while this folder
     * is reserved, because an older version may still be writing them.
     *
     * @return notes for the log. A failure does not matter, and the next start tries again
     */
    static List<String> deleteOldFiles(Path folder) {
        List<String> notes = new ArrayList<>();
        for (String name : OLD_FILES) {
            Path file = folder.resolve(name);
            if (isFile(file)) {
                try {
                    Files.delete(file);
                } catch (IOException e) {
                    notes.add("A log file of an older version was not deleted: " + SafeThrowableConverter.describe(e));
                }
            }
        }
        return notes;
    }

    /**
     * Folders and links with these names are not from Spawnkeeper.
     */
    private static boolean isFile(Path file) {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }
}
