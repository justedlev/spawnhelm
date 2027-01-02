package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.mods.catalog.InstallPlan.Change;
import io.github.justedlev.spawnhelm.mods.catalog.ModVersion.Dependency;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Adds the required dependencies to the chosen mods, and refuses combinations that cannot work.
 */
final class InstallPlanner {

    private final ModCatalog catalog;
    private final ModTarget target;
    private final List<InstalledMod> installed;
    private final Map<ModId, ModVersion> planned = new LinkedHashMap<>();
    private final ModLookup lookup;

    InstallPlanner(ModCatalog catalog, ModTarget target, List<InstalledMod> installed) {
        this.catalog = catalog;
        this.target = target;
        this.installed = installed;
        lookup = new ModLookup(catalog, target);
        lookup.know(installed);
    }

    /**
     * Plans the best version of each mod.
     */
    InstallPlan install(List<ModProject> projects) throws IOException, InterruptedException, UserException {
        List<ModVersion> versions = new ArrayList<>();
        for (ModProject project : projects) {
            lookup.know(project);
            if (installed.stream().anyMatch(mod -> mod.is(project))) {
                throw new UserException("error.catalog.installed", project.title());
            }
            ModVersion best = catalog.versions(project.id(), target).stream()
                    .filter(version -> version.side().worksOnServer())
                    .findFirst()
                    .orElseThrow(() -> new UserException(
                            "error.catalog.no-version",
                            project.title(),
                            target.loader().title(),
                            target.gameVersion()
                    ));
            if (!best.file().isDownloadable()) {
                throw new PageOnlyException(project.id(), project.title());
            }
            versions.add(best);
        }
        return plan(versions);
    }

    /**
     * Tells the user that an update has to be downloaded by hand.
     */
    void leaveOut(InstalledMod mod) {
        lookup.notice("catalog.notice.page-only", mod.title(), mod.version().projectId().source().title());
    }

    InstallPlan plan(Collection<ModVersion> chosen) throws IOException, InterruptedException, UserException {
        chosen.forEach(version -> planned.put(version.projectId(), version));
        Set<ModId> requested = Set.copyOf(planned.keySet());
        Deque<ModVersion> open = new ArrayDeque<>(chosen);
        while (!open.isEmpty()) {
            ModVersion version = open.remove();
            if (planned.get(version.projectId()) != version) {
                continue;
            }
            for (Dependency dependency : version.dependencies(Dependency.Type.REQUIRED)) {
                resolve(version, dependency).ifPresent(added -> {
                    planned.put(added.projectId(), added);
                    planned.keySet().removeIf(project -> !requested.contains(project)
                            && QuiltLibraries.replaces(target, added.projectId(), project));
                    open.add(added);
                });
            }
        }
        checkIncompatible();
        lookup.load(planned.keySet());
        List<Change> changes = new ArrayList<>();
        for (ModVersion version : planned.values()) {
            changes.add(new Change(
                    version,
                    lookup.title(version.projectId()),
                    replaced(version),
                    !requested.contains(version.projectId())
            ));
        }
        return new InstallPlan(target, List.copyOf(changes), lookup.notices());
    }

    /**
     * Returns the version to add for a dependency, or nothing if none has to be added.
     */
    private Optional<ModVersion> resolve(ModVersion parent, Dependency dependency)
            throws IOException, InterruptedException, UserException {
        Optional<ModId> known = lookup.project(dependency);
        if (known.isEmpty()) {
            lookup.notice(
                    "catalog.notice.external",
                    lookup.title(parent.projectId()),
                    parent.projectId().source().title()
            );
            return Optional.empty();
        }
        ModId project = known.get();
        lookup.prepare(List.of(project));
        // Authors often name just the version that was current then, so any installed one that fits is kept.
        if (isPresent(project)) {
            return Optional.empty();
        }
        List<ModVersion> candidates = lookup.candidates(project, dependency);
        if (candidates.isEmpty()) {
            throw new UserException(
                    "error.catalog.dependency",
                    lookup.title(parent.projectId()),
                    lookup.title(project),
                    target.loader().title(),
                    target.gameVersion()
            );
        }
        Optional<ModVersion> added = candidates.stream()
                .filter(candidate -> candidate.side().worksOnServer())
                .findFirst();
        if (added.isEmpty()) {
            lookup.notice("catalog.notice.client-only", lookup.title(parent.projectId()), lookup.title(project));
        }
        if (added.isPresent() && !added.get().file().isDownloadable()) {
            throw new PageOnlyException(project, lookup.title(project), lookup.title(parent.projectId()));
        }
        return added;
    }

    private boolean isPresent(ModId project) {
        // The list of installed mods can know ids from other sources that the details do not show.
        if (installed.stream().anyMatch(mod -> mod.isProject(project) && mod.version().fits(target))) {
            return true;
        }
        // An installed version for another Minecraft version does not help, so it is replaced.
        return Stream.concat(
                        planned.values().stream(),
                        installed.stream()
                                .filter(InstalledMod::isKnown)
                                .map(InstalledMod::version)
                                .filter(version -> version.fits(target))
                )
                .map(ModVersion::projectId)
                .anyMatch(id -> lookup.isSame(id, project) || QuiltLibraries.replaces(target, id, project));
    }

    private void checkIncompatible() throws IOException, InterruptedException, UserException {
        List<ModVersion> all = new ArrayList<>(planned.values());
        installed.stream().filter(mod -> mod.isKnown() && planned.values().stream()
                .noneMatch(version -> isReplacedBy(mod, version))).map(InstalledMod::version).forEach(all::add);
        lookup.prepare(all.stream()
                .flatMap(version -> version.dependencies(Dependency.Type.INCOMPATIBLE).stream())
                .map(Dependency::projectId)
                .filter(Objects::nonNull)
                .toList());
        for (ModVersion version : all) {
            for (ModVersion other : all) {
                boolean isNew = planned.containsValue(version) || planned.containsValue(other);
                if (isNew && other != version && excludes(version, other)) {
                    throw new UserException(
                            "error.catalog.incompatible",
                            lookup.title(version.projectId()),
                            lookup.title(other.projectId())
                    );
                }
            }
        }
    }

    private boolean excludes(ModVersion version, ModVersion other) {
        return QuiltLibraries.replaces(target, version.projectId(), other.projectId())
                || version.dependencies(Dependency.Type.INCOMPATIBLE).stream()
                .anyMatch(excluded -> excluded.matches(other)
                        || excluded.projectId() != null && excluded.projectId().source() != other.projectId().source()
                        && lookup.isSame(excluded.projectId(), other.projectId()));
    }

    private List<InstalledMod> replaced(ModVersion version) {
        return installed.stream().filter(mod -> mod.isKnown() && isReplacedBy(mod, version)).toList();
    }

    private boolean isReplacedBy(InstalledMod mod, ModVersion version) {
        ModId project = mod.version().projectId();
        return mod.isProject(version.projectId()) || lookup.isSame(project, version.projectId())
                || QuiltLibraries.replaces(target, version.projectId(), project)
                // For another Minecraft version, it can no longer do its job.
                || !mod.version().fits(target) && QuiltLibraries.replaces(target, project, version.projectId());
    }
}
