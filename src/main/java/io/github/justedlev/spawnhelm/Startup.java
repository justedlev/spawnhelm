package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.LogSystem;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * The storage and the technical settings of one start of the application, and what this start owns: the lock of the data
 * folder and the log files in it. Another copy may be writing these files, so they are only opened with the lock.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class Startup implements AutoCloseable {

    @Getter
    private final AppStorage storage;
    private final Configuration.Loaded loaded;
    /**
     * Why the data cannot be used, or null.
     */
    private final UserException problem;
    private boolean logging;

    /**
     * Takes over the data of an older version and reserves the data folder. A problem is kept for
     * {@link #checkReserved}, because the interface can only show it later.
     */
    static Startup reserve(AppStorage storage) {
        try {
            // First, because all other steps create the new folder, which would stop the next attempt.
            storage.moveOldFolder();
            storage.checkWritable();
            storage.lock();
            storage.renameConfiguration();
            return new Startup(storage, Configuration.load(storage.configurationFile()), null);
        } catch (UserException e) {
            storage.unlock();
            return new Startup(storage, new Configuration.Loaded(Configuration.defaults(), List.of()), e);
        }
    }

    Configuration configuration() {
        return loaded.configuration();
    }

    /**
     * Whether a second copy could open the same data without being noticed, because the drive does not support locks.
     */
    boolean isUnprotected() {
        return storage.lockProblem() != null;
    }

    void checkReserved() throws UserException {
        if (problem != null) {
            throw problem;
        }
    }

    /**
     * Starts to write to the log files, unless the data is not reserved. Then the messages stay on the standard error
     * stream.
     */
    void startLog() {
        if (problem != null) {
            return;
        }
        logging = true;
        LogSystem.start(storage.logDirectory(), configuration());
        // Only the packaged jar file knows its version.
        String version = Startup.class.getPackage().getImplementationVersion();
        LOG.info("Spawnhelm " + (version == null ? "(development version)" : version) + " started, Java "
                + System.getProperty("java.version") + ", " + System.getProperty("os.name") + " "
                + System.getProperty("os.version"));
        loaded.problems().forEach(LOG::warn);
        if (isUnprotected()) {
            LOG.warn("The drive does not support file locks, so a second copy is not noticed", storage.lockProblem());
        }
    }

    /**
     * Lets another copy use the data after a failed start. The log files are closed first, because they belong to the
     * data. After a successful start, the end of the process does both, so that the last messages are still written.
     */
    @Override
    public void close() {
        if (logging) {
            logging = false;
            LogSystem.startConsole();
        }
        storage.unlock();
    }
}
