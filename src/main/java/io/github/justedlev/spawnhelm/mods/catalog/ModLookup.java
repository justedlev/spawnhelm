package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.mods.catalog.InstallPlan.Notice;
import io.github.justedlev.spawnhelm.mods.catalog.ModVersion.Dependency;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Finds the mods that other mods need, and collects what the user should know about them.
 */
@RequiredArgsConstructor
final class ModLookup {

    private final ModCatalog catalog;
    private final ModTarget target;
    private final Map<ModId, ModProject> projects = new HashMap<>();
    private final Map<ModId, ModVersion> pinned = new HashMap<>();
    private final List<Notice> notices = new ArrayList<>();

    /**
     * Returns the project a dependency belongs to, or nothing if it is not in the catalog.
     */
    Optional<ModId> project(Dependency dependency) throws IOException, InterruptedException, UserException {
        if (dependency.projectId() != null || dependency.versionId() == null) {
            return Optional.ofNullable(dependency.projectId());
        }
        return pinned(dependency).map(ModVersion::projectId);
    }

    /**
     * Returns the versions of the dependency that fit: the one its author chose, or else all, best first.
     */
    List<ModVersion> candidates(ModId project, Dependency dependency)
            throws IOException, InterruptedException, UserException {
        Optional<ModVersion> chosen = pinned(dependency)
                .filter(version -> version.projectId().equals(project) && version.file() != null
                        && version.fits(target));
        if (chosen.isPresent()) {
            return List.of(chosen.get());
        }
        return catalog.versions(project, target);
    }

    /**
     * Returns the version that the author of the mod chose, or nothing if there is none or it is not in the catalog.
     */
    private Optional<ModVersion> pinned(Dependency dependency)
            throws IOException, InterruptedException, UserException {
        ModId id = dependency.versionId();
        if (id == null) {
            return Optional.empty();
        }
        if (!pinned.containsKey(id)) {
            pinned.put(id, catalog.versions(List.of(id)).get(id));
        }
        return Optional.ofNullable(pinned.get(id));
    }

    void know(Collection<InstalledMod> mods) {
        mods.stream()
                .filter(mod -> mod.project() != null)
                .forEach(mod -> know(mod.project()));
    }

    void know(ModProject project) {
        projects.put(project.id(), project);
    }

    String title(ModId project) throws IOException, InterruptedException, UserException {
        load(Set.of(project));
        return projects.get(project).title();
    }

    /**
     * Whether both are the same mod. Ids from different sources are only recognized after {@link #prepare}.
     */
    boolean isSame(ModId project, ModId other) {
        if (project.source() == other.source()) {
            return project.equals(other);
        }
        ModProject details = projects.get(project);
        ModProject others = projects.get(other);
        return QuiltLibraries.isSame(project, other)
                || details != null && others != null && details.isSame(others);
    }

    /**
     * Loads what is needed to compare these mods with those from other sources.
     */
    void prepare(Collection<ModId> ids) throws IOException, InterruptedException, UserException {
        if (catalog.isMixed()) {
            load(ids);
        }
    }

    void load(Collection<ModId> ids) throws IOException, InterruptedException, UserException {
        Set<ModId> missing = ids.stream().filter(id -> !projects.containsKey(id)).collect(Collectors.toSet());
        Map<ModId, ModProject> loaded = catalog.projects(missing);
        missing.forEach(id -> projects.put(id, loaded.getOrDefault(id, unknown(id))));
    }

    private static ModProject unknown(ModId id) {
        return new ModProject(id, id.value(), "", "", 0, null, List.of());
    }

    void notice(String key, String... arguments) {
        Notice notice = new Notice(key, List.of(arguments));
        if (!notices.contains(notice)) {
            notices.add(notice);
        }
    }

    List<Notice> notices() {
        return List.copyOf(notices);
    }
}
