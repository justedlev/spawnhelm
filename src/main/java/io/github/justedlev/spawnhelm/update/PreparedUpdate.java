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
     * Ends {@link #begin} sooner if this is safe. Called by another thread while it runs. It can still succeed, so call
     * {@link #discard} after it in any case.
     */
    default void cancel() {
    }

    /**
     * Whether the system has already replaced the files of the running version. Neither canceling nor {@link #discard}
     * can undo this, so the next start uses the new version.
     */
    default boolean isInstalled() {
        return false;
    }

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
