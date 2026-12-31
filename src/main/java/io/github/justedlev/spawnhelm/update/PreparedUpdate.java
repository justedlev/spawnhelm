package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;

/**
 * A new version that was downloaded and checked. Nothing of the running version has changed yet.
 *
 * <p>After {@link #begin}, call either {@link #finish} and end the application, or {@link #discard}.
 */
public interface PreparedUpdate {

    /**
     * Does everything that is possible while the application is running, and starts the process that waits for its end.
     * This is slow. If it fails, the running version stays.
     */
    void begin() throws IOException, InterruptedException, UserException;

    /**
     * The last step before the application ends. If it fails, the running version stays.
     */
    void finish() throws IOException;

    /**
     * Deletes what was downloaded, and stops the process that waits. A package that the system has already installed
     * stays, and is used from the next start on.
     */
    void discard();
}
