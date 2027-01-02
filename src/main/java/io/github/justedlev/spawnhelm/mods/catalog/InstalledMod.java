package io.github.justedlev.spawnhelm.mods.catalog;

import lombok.With;

import java.util.Set;

/**
 * A mod file in a {@code mods} folder.
 *
 * @param version what the catalog knows about the file, or null if it does not know it
 * @param project the mod that the version belongs to, or null if it is not known
 * @param others  the ids of the same mod in other sources, as far as they are known
 */
@With
public record InstalledMod(ModFolder.Entry entry, ModVersion version, ModProject project, Set<ModId> others) {

    static InstalledMod unknown(ModFolder.Entry entry) {
        return new InstalledMod(entry, null, null, Set.of());
    }

    public boolean isKnown() {
        return version != null;
    }

    /**
     * The name of the mod, or the file name if the mod is not known.
     */
    public String title() {
        return project == null ? entry.fileName() : project.title();
    }

    boolean isProject(ModId id) {
        return isKnown() && (version.projectId().equals(id) || others.contains(id));
    }

    /**
     * Whether this file is the given mod, also if it comes from another source.
     */
    public boolean is(ModProject other) {
        return isProject(other.id()) || other.others().stream().anyMatch(this::isProject)
                || project != null && project.isSame(other);
    }
}
