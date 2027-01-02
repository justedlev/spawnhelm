package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/**
 * The mods of one source. All ids in the parameters and results belong to this source. Its answers are untrusted, so an
 * implementation checks ids, names, addresses, and whether a version really fits the server.
 */
interface SourceCatalog {

    /**
     * Returns the most relevant mods that run on the server, or the most popular ones for an empty query.
     */
    List<ModProject> search(ModTarget target, String query) throws IOException, InterruptedException, UserException;

    /**
     * Returns the mods with these ids. Unknown ones are missing in the result.
     */
    Map<ModId, ModProject> projects(Collection<ModId> ids) throws IOException, InterruptedException, UserException;

    /**
     * Returns the versions of a mod that fit the server and have a file, best first.
     */
    List<ModVersion> versions(ModId project, ModTarget target) throws IOException, InterruptedException, UserException;

    Map<ModId, ModVersion> versions(Collection<ModId> ids) throws IOException, InterruptedException, UserException;

    /**
     * Recognizes files by their content. The keys of the result are the SHA-512 checksums of the files, and unknown
     * files are missing.
     */
    Map<String, ModVersion> identify(Collection<ModFolder.Entry> files)
            throws IOException, InterruptedException, UserException;

    /**
     * Returns the newest version for each of the given files, whether or not it is newer than the file.
     *
     * @param installed versions from this source by the SHA-512 checksum of their file, like the result
     * @param loader    one of {@link ModTarget#loaderIds()}
     */
    Map<String, ModVersion> latest(
            Map<String, ModVersion> installed,
            ModTarget target,
            String loader,
            boolean onlyReleases
    )
            throws IOException, InterruptedException, UserException;

    /**
     * Downloads a mod and verifies its checksum. The target is deleted if this fails.
     */
    void download(ModVersion.File file, Path target, LongConsumer onReceived)
            throws IOException, InterruptedException, UserException;
}
