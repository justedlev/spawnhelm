package io.github.justedlev.spawnkeeper.update;

import io.github.justedlev.spawnkeeper.UserException;

import java.io.IOException;

/**
 * A new version that was downloaded and checked, and waits for the user. The current one has not been changed.
 */
public interface PreparedUpdate {

    String version();

    /**
     * Begins the installation. The application must close right afterwards. Call this only after all servers have
     * stopped.
     *
     * @return whether the application starts again by itself. Otherwise, the new version is installed, but the user
     * has to start it.
     * @throws UserException if the installation cannot begin. The current version keeps working.
     */
    boolean install() throws IOException, InterruptedException, UserException;

    /**
     * Deletes the files, if the user does not want to install them.
     */
    void discard();
}
