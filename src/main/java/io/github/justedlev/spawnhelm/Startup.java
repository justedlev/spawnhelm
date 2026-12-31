package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.LogSystem;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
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
     * What happened to the data of an older version, for the log.
     */
    private final List<String> notes;
    /**
     * Why the data cannot be used, or null.
     */
    private final UserException problem;
    private boolean logging;

    /**
     * Reserves the data folder and takes over the data of an older version. A problem is kept for
     * {@link #checkReserved}, because the interface can only show it later.
     */
    static Startup reserve(AppStorage storage) {
        try {
            storage.checkWritable();
            storage.lock();
            List<String> notes = storage.moveOldData();
            storage.renameConfiguration();
            return new Startup(storage, Configuration.load(storage.configurationFile()), notes, null);
        } catch (UserException e) {
            storage.unlock();
            return new Startup(storage, new Configuration.Loaded(Configuration.defaults(), List.of()), List.of(), e);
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
        try {
            LogSystem.start(storage.prepareLogDirectory(), configuration().logging());
        } catch (IOException e) {
            // The application works without the file, and the messages still go to the standard error stream.
            LOG.warn("There is no folder for the log files", e);
        }
        // Only the packaged jar file knows its version.
        String version = Startup.class.getPackage().getImplementationVersion();
        LOG.info("Spawnhelm " + (version == null ? "(development version)" : version) + " started, Java "
                + System.getProperty("java.version") + ", " + System.getProperty("os.name") + " "
                + System.getProperty("os.version"));
        notes.forEach(LOG::warn);
        loaded.problems().forEach(LOG::warn);
        if (isUnprotected()) {
            LOG.warn("The drive does not support file locks, so a second copy is not noticed", storage.lockProblem());
        }
    }

    /**
     * Lets another copy use the data. The log files are closed first, because they belong to the data. After a
     * successful start, call it only when all servers have stopped, so that the last messages are still written.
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
