package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.LogSystem;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.List;

/**
 * The storage and the settings of one start of the application, and what that start owns: the lock of the data folder
 * and the log files. Another copy may be writing these files, so they are only opened after the lock is taken.
 *
 * <p>Close it if the start fails. After a successful start it stays open, and the operating system releases everything
 * when the process ends: servers are still stopped, and their messages logged, while Java shuts down.
 */
@Slf4j
final class Startup implements AutoCloseable {

    @Getter
    private final AppStorage storage;
    private Configuration.Loaded loaded;
    private List<String> notes = List.of();
    private boolean reserved;
    private boolean logging;
    /**
     * Why the data cannot be used, or null.
     */
    private UserException problem;

    /**
     * Only reads the settings. Nothing is reserved yet.
     */
    Startup(AppStorage storage) {
        this.storage = storage;
        loaded = Configuration.load(storage.configurationFile());
    }

    /**
     * Reserves the data and then starts the log. If the data cannot be reserved, {@link #reserve} reports it again when
     * the interface can show it, and the log stays on the standard error stream.
     */
    static Startup prepare(AppStorage storage) {
        Startup startup = new Startup(storage);
        try {
            startup.reserve();
            startup.startLog();
        } catch (UserException e) {
            // Kept in the object.
        } catch (RuntimeException | Error e) {
            startup.close();
            throw e;
        }
        return startup;
    }

    Configuration configuration() {
        return loaded.configuration();
    }

    /**
     * Reserves the data for this copy of the application, and moves the files of an older version. Only the first call
     * does it, and later ones have the same result.
     */
    void reserve() throws UserException {
        if (problem != null) {
            throw problem;
        }
        if (reserved) {
            return;
        }
        try {
            storage.checkWritable();
            storage.lock();
            reserved = true;
            notes = storage.moveFiles();
            // Again, because another copy could have moved or changed the file until now.
            loaded = Configuration.load(storage.configurationFile());
        } catch (UserException e) {
            release();
            problem = e;
            throw e;
        }
    }

    private void startLog() {
        logging = true;
        try {
            LogSystem.start(storage.logDirectory(), configuration());
        } catch (IOException e) {
            LogSystem.startConsole();
            // The application works without the file, and the messages still go to the standard error stream.
            LOG.warn("The log file cannot be written", e);
        }
        // Only the packaged jar file knows its version.
        String version = Startup.class.getPackage().getImplementationVersion();
        LOG.info("Spawnkeeper " + (version == null ? "(development version)" : version) + " started, Java "
                + System.getProperty("java.version") + ", " + System.getProperty("os.name") + " "
                + System.getProperty("os.version"));
        notes.forEach(LOG::warn);
        loaded.problems().forEach(LOG::warn);
    }

    /**
     * Lets another copy use the data. This one must not write to it anymore, so its log leaves the files first.
     */
    @Override
    public void close() {
        if (logging) {
            logging = false;
            LogSystem.startConsole();
        }
        release();
    }

    private void release() {
        if (reserved) {
            reserved = false;
            storage.unlock();
        }
    }
}
