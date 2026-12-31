package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Checksums;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;

/**
 * Downloads a file of a release of Spawnhelm.
 *
 * <p>The checksum comes from GitHub, like the file. It finds a damaged download, but does not protect against a release
 * that somebody else has changed.
 */
@RequiredArgsConstructor
public final class ReleaseDownload {

    /**
     * Not configurable, and not taken from the list of releases, so that nothing else can choose where an installer
     * comes from.
     */
    public static final URI ADDRESS = URI.create("https://github.com/justedlev/spawnhelm/releases/download/");

    private final Downloader downloader;
    private final URI address;

    /**
     * Creates the target, which must not exist. It stays only if it is the expected file.
     */
    public void save(String version, Release.File file, Path target, TransferProgress progress)
            throws IOException, InterruptedException, UserException {
        if (!ReleaseCheck.isRelease(version)) {
            throw new IllegalArgumentException(version);
        }
        URI uri = address.resolve("v" + version + "/" + Downloader.encode(file.name()));
        MessageDigest digest = Checksums.digest("SHA-256");
        long[] received = new long[1];
        boolean correct = false;
        // Whoever has created the file may also delete it.
        OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            try (output) {
                downloader.fetch(
                        uri,
                        part -> {
                            received[0] += part.length;
                            if (received[0] > file.size()) {
                                throw new UserException("error.download.checksum");
                            }
                            output.write(part);
                            digest.update(part);
                            progress.accept((double) received[0] / file.size());
                        }
                );
            }
            if (!Checksums.finish(digest).equals(file.sha256())) {
                throw new UserException("error.download.checksum");
            }
            correct = true;
        } finally {
            if (!correct) {
                Files.deleteIfExists(target);
            }
        }
    }
}
