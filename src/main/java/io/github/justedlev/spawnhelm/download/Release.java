package io.github.justedlev.spawnhelm.download;

import java.util.List;

/**
 * A released version of Spawnhelm.
 *
 * @param version such as {@code 1.3.0}
 * @param changes what is new since the version that was compared, as plain text
 * @param files   the installers and portable archives that can be checked after the download. Empty until they are
 *                added, a few minutes after the release.
 */
public record Release(String version, String changes, List<File> files) {

    /**
     * @param sha256 the checksum of the content, as lowercase hexadecimal text
     */
    public record File(String name, long size, String sha256) {
    }
}
