package io.github.justedlev.spawnkeeper.files;

import java.io.IOException;

/**
 * Follows the export or the import of a server. An exception cancels it, and everything it has created is deleted.
 */
public interface TransferProgress {

    /**
     * Called often, also while the share does not change.
     *
     * @param share from 0 to 1
     */
    void accept(double share) throws IOException;
}
