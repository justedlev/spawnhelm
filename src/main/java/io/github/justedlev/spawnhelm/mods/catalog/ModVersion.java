package io.github.justedlev.spawnhelm.mods.catalog;

import java.net.URI;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * One published version of a mod.
 *
 * @param file the file to install, or null if the version has none that can be verified
 */
public record ModVersion(
        ModId id,
        ModId projectId,
        String number,
        Set<String> gameVersions,
        Set<String> loaders,
        ModSide side,
        boolean release,
        Instant published,
        List<Dependency> dependencies,
        File file
) {

    /**
     * The name comes from the internet, so it is only used through {@link ModFolder}.
     *
     * @param uri       where the file is, or null if it can only be downloaded from the page of the mod
     * @param algorithm how the checksum is calculated, as the source publishes it
     */
    public record File(String name, URI uri, String algorithm, String checksum, long size) {

        boolean isDownloadable() {
            return uri != null;
        }
    }

    /**
     * At least one of the ids can be null.
     */
    public record Dependency(ModId projectId, ModId versionId, Type type) {

        public enum Type {
            REQUIRED, INCOMPATIBLE, OTHER
        }

        boolean matches(ModVersion version) {
            return versionId != null ? versionId.equals(version.id()) : version.projectId().equals(projectId);
        }
    }

    /**
     * Releases first, then versions made for the loader itself, then the newest.
     */
    static Comparator<ModVersion> bestFirst(ModTarget target) {
        return Comparator.comparing(ModVersion::release)
                .thenComparing((ModVersion version) -> version.isPreferred(target))
                .thenComparing(ModVersion::published).reversed();
    }

    boolean fits(ModTarget target) {
        return target.loaderIds().stream().anyMatch(loaders::contains) && gameVersions.contains(target.gameVersion());
    }

    /**
     * Whether the author made this version for the loader of the server itself, not only for one it also supports.
     */
    boolean isPreferred(ModTarget target) {
        return loaders.contains(target.loaderIds().get(0));
    }

    List<Dependency> dependencies(Dependency.Type type) {
        return dependencies.stream().filter(dependency -> dependency.type() == type).toList();
    }
}
