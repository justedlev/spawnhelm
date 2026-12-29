package io.github.justedlev.spawnhelm.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.List;

/**
 * Finds a folder for the log files that belongs only to Spawnhelm.
 *
 * <p>The log continues an existing {@code latest.log} and later moves it away. Minecraft uses the same name, so a
 * folder that already has other files must never get the log.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class LogFolder {

    /**
     * Next to the usual folder, only for users who already have something else there.
     */
    private static final String OTHER_NAME = "spawnhelm-logs";
    /**
     * An empty file that shows that Spawnhelm has created the folder, or found it empty. The names of the other files
     * do not show it, because the user can choose the name of the log file.
     */
    static final String MARK = ".spawnhelm-logs";

    /**
     * Returns the usual folder or the other one, and creates it if it does not exist. Call it while the data is locked.
     *
     * @throws IOException if no folder can be used, with the reason for the first one
     */
    static Path prepare(Path usual) throws IOException {
        IOException problem = null;
        for (Path folder : List.of(usual, usual.resolveSibling(OTHER_NAME))) {
            try {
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
        // The lock does not protect the target of a link, which another copy could use too.
        if (!FileTree.isRealDirectory(folder)) {
            throw new NotDirectoryException(folder.toString());
        }
        Path mark = folder.resolve(MARK);
        if (Files.isRegularFile(mark, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!FileTree.children(folder).isEmpty()) {
            throw new DirectoryNotEmptyException(folder.toString());
        }
        Files.createFile(mark);
    }
}
