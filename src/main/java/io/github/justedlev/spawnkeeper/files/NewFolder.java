package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.UserException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

/**
 * Creates the folder of a server completely or not at all.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class NewFolder {

    private static final int DELETION_ATTEMPTS = 20;
    private static final Duration DELETION_DELAY = Duration.ofMillis(250);

    /**
     * Puts files into the new folder.
     */
    public interface Work<T> {
        T run() throws IOException, InterruptedException, UserException;
    }

    /**
     * Deletes files, and can be repeated.
     */
    public interface Deletion {
        void run() throws IOException;
    }

    /**
     * Runs the work for the given directory, which must be empty or missing. If the work fails, the directory is as
     * before, and folders around it that did not exist are deleted too.
     */
    public static <T> T fill(Path directory, Work<T> work) throws IOException, InterruptedException, UserException {
        List<Path> created = Stream.iterate(directory.toAbsolutePath(), path -> path != null, Path::getParent)
                .takeWhile(Files::notExists)
                .toList();
        Files.createDirectories(directory);
        // A failure deletes everything in the folder, so nothing else may be there.
        try (Stream<Path> files = Files.list(directory)) {
            if (files.findAny().isPresent()) {
                throw new UserException("error.folder.exists", directory);
            }
        }
        boolean filled = false;
        try {
            T result = work.run();
            filled = true;
            return result;
        } finally {
            if (!filled) {
                discard(directory, created);
            }
        }
    }

    /**
     * Repeats a deletion for a few seconds, because Windows can keep the files of a process in use for a moment after
     * it has ended.
     */
    public static void retry(Deletion deletion) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                deletion.run();
                return;
            } catch (IOException e) {
                if (attempt == DELETION_ATTEMPTS) {
                    throw e;
                }
                Thread.sleep(DELETION_DELAY);
            }
        }
    }

    /**
     * The reason of the failure is more useful than a problem here, so that one is only logged.
     */
    private static void discard(Path directory, List<Path> created) {
        try {
            retry(() -> {
                if (Files.exists(directory)) {
                    ServerFiles.discard(directory);
                }
                try {
                    for (Path folder : created) {
                        Files.deleteIfExists(folder);
                    }
                } catch (DirectoryNotEmptyException e) {
                    // Something else has begun to use a folder around it.
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            LOG.error("The files of the unfinished server were not deleted", e);
        }
    }
}
