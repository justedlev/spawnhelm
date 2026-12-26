package io.github.justedlev.spawnkeeper.download;

import io.github.justedlev.spawnkeeper.UserException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.DoubleConsumer;

/**
 * Downloads a file of a release of Spawnkeeper.
 */
public final class ReleaseDownload {

    private final Downloader downloader;

    public ReleaseDownload(Duration stallTimeout) {
        downloader = new Downloader(stallTimeout);
    }

    /**
     * The file appears only if its checksum is right. Interrupting the thread cancels the download.
     *
     * @param progress receives a share from 0 to 1
     */
    public void download(Release.File file, Path target, DoubleConsumer progress)
            throws IOException, InterruptedException, UserException {
        downloader.file(file.uri(), target, file.size(), Downloader.checksum("SHA-256", file.sha256()), progress);
    }
}
