package io.github.justedlev.spawnkeeper.download;

import java.net.URI;
import java.util.List;
import java.util.Optional;

/**
 * A released version of Spawnkeeper that is newer than the running one.
 *
 * @param version for example {@code 1.3.0}
 * @param changes what changed in this version and in those between it and the running one, as plain text
 * @param files   the files that are ready to be downloaded. They are added some minutes after the release.
 */
public record Release(String version, String changes, List<File> files) {

    /**
     * @param size   in bytes
     * @param sha256 the checksum that GitHub calculated when the file was uploaded
     */
    public record File(String name, URI uri, long size, String sha256) {
    }

    public Release {
        files = List.copyOf(files);
    }

    public Optional<File> file(String name) {
        return files.stream()
                .filter(file -> file.name().equals(name))
                .findFirst();
    }
}
