package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.ServerLayout;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.server.LogScope;
import io.github.justedlev.spawnhelm.server.Server;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.DoubleConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Installs, updates, and removes the mods of a server.
 */
@Slf4j
@RequiredArgsConstructor
public final class ServerMods {

    @Getter
    private final ModCatalog catalog;

    /**
     * What the {@code mods} folder of a server contains.
     *
     * @param updates  newer versions by checksum of the installed file
     * @param failures why some sources could not be asked. Their mods can be unknown.
     * @param problem  why the catalog could not be asked at all, or null. The mods are then unknown.
     */
    public record Overview(
            ModTarget target,
            List<InstalledMod> mods,
            Map<String, ModVersion> updates,
            Map<ModSource, Exception> failures,
            Exception problem
    ) {

        public Optional<ModVersion> update(InstalledMod mod) {
            return Optional.ofNullable(updates.get(mod.entry().sha512()));
        }
    }

    public ClientSync clientSync() {
        return new ClientSync(catalog);
    }

    public Overview load(Server server) throws IOException, InterruptedException, UserException {
        ModTarget target = ModTarget.detect(server.profile());
        List<ModFolder.Entry> entries = folder(server).list();
        SourceFailures failures = new SourceFailures();
        try {
            List<InstalledMod> mods = identify(catalog, entries, failures);
            Map<String, ModVersion> updates = updates(target, mods, failures);
            return new Overview(target, mods, updates, failures.all(), null);
        } catch (IOException | UserException e) {
            // Without a connection, the files can still be shown and removed.
            return new Overview(target, entries.stream().map(InstalledMod::unknown).toList(), Map.of(), Map.of(), e);
        }
    }

    static List<InstalledMod> identify(ModCatalog catalog, List<ModFolder.Entry> entries, SourceFailures failures)
            throws IOException, InterruptedException, UserException {
        Collection<Map<String, ModVersion>> found =
                catalog.askAll(failures, (source, mods) -> mods.identify(entries)).values();
        Map<ModId, ModProject> projects = catalog.projects(
                found.stream()
                        .flatMap(versions -> versions.values().stream())
                        .map(ModVersion::projectId)
                        .collect(Collectors.toSet()),
                failures
        );
        List<InstalledMod> mods = entries.stream().map(entry -> {
            // The preferred source comes first.
            List<ModVersion> versions = found.stream()
                    .map(known -> known.get(entry.sha512()))
                    .filter(Objects::nonNull)
                    .toList();
            return versions.isEmpty() ? InstalledMod.unknown(entry) : new InstalledMod(
                    entry,
                    versions.getFirst(),
                    projects.get(versions.getFirst().projectId()),
                    versions.stream().skip(1).map(ModVersion::projectId).collect(Collectors.toSet())
            );
        }).toList();
        return catalog.isMixed() ? connect(catalog, mods, failures) : mods;
    }

    /**
     * Finds out which installed mods are needed by mods from another source, where they have another id.
     */
    private static List<InstalledMod> connect(ModCatalog catalog, List<InstalledMod> mods, SourceFailures failures)
            throws IOException, InterruptedException, UserException {
        Set<ModId> missing = mods.stream()
                .filter(InstalledMod::isKnown)
                .flatMap(mod -> mod.version().dependencies(ModVersion.Dependency.Type.REQUIRED).stream())
                .map(ModVersion.Dependency::projectId)
                .filter(id -> id != null && mods.stream().noneMatch(mod -> mod.isProject(id)))
                .collect(Collectors.toSet());
        Collection<ModProject> needed = catalog.projects(missing, failures).values();
        return mods.stream()
                .map(mod -> mod.project() == null ? mod : mod.withOthers(Stream.concat(
                        mod.others().stream(),
                        needed.stream().filter(mod.project()::isSame).map(ModProject::id)
                ).collect(Collectors.toSet())))
                .toList();
    }

    private Map<String, ModVersion> updates(ModTarget target, List<InstalledMod> mods, SourceFailures failures)
            throws IOException, InterruptedException, UserException {
        Map<String, ModVersion> updates = new HashMap<>();
        catalog.askAll(
                failures,
                (source, versions) -> updates(
                        versions,
                        target,
                        mods.stream()
                                .filter(mod -> mod.isKnown() && mod.version().projectId().source() == source)
                                // A server can have two copies of the same file.
                                .collect(Collectors.toMap(
                                        mod -> mod.entry().sha512(),
                                        InstalledMod::version,
                                        (first, second) -> first
                                ))
                )
        ).values().forEach(updates::putAll);
        return updates;
    }

    private static Map<String, ModVersion> updates(
            SourceCatalog source,
            ModTarget target,
            Map<String, ModVersion> known
    )
            throws IOException, InterruptedException, UserException {
        Map<String, ModVersion> latest = latest(source, target, known, known.keySet(), true);
        // Users of a beta get newer betas, and so do mods that have no release.
        Set<String> unstable = new HashSet<>(known.keySet());
        unstable.removeIf(checksum -> latest.containsKey(checksum) && known.get(checksum).release());
        latest.putAll(latest(source, target, known, unstable, false));
        latest.entrySet().removeIf(entry -> !isUpdate(known.get(entry.getKey()), entry.getValue(), target));
        return latest;
    }

    /**
     * Asks for one loader after the other. A mod made for the loader of the server is not replaced with a newer version
     * that is only made for another one.
     */
    private static Map<String, ModVersion> latest(
            SourceCatalog source,
            ModTarget target,
            Map<String, ModVersion> known,
            Set<String> checksums,
            boolean onlyReleases
    )
            throws IOException, InterruptedException, UserException {
        Map<String, ModVersion> latest = new HashMap<>();
        Set<String> open = new HashSet<>(checksums);
        for (String loader : target.loaderIds()) {
            Map<String, ModVersion> installed = open.stream()
                    .collect(Collectors.toMap(checksum -> checksum, known::get));
            Map<String, ModVersion> found = source.latest(installed, target, loader, onlyReleases);
            latest.putAll(found);
            open.removeIf(checksum -> {
                ModVersion current = known.get(checksum);
                return current.fits(target) && current.isPreferred(target)
                        || found.containsKey(checksum) && isUpdate(current, found.get(checksum), target);
            });
        }
        return latest;
    }

    private static boolean isUpdate(ModVersion current, ModVersion candidate, ModTarget target) {
        return candidate.projectId().equals(current.projectId()) && !candidate.id().equals(current.id())
                && candidate.side().worksOnServer()
                // After the server changed its Minecraft version, the right file can also be an older one.
                && (!current.fits(target) || candidate.published().isAfter(current.published()));
    }

    public InstallPlan planInstall(Overview overview, List<ModProject> projects)
            throws IOException, InterruptedException, UserException {
        return new InstallPlanner(catalog, overview.target(), overview.mods()).install(projects);
    }

    public InstallPlan planUpdate(Overview overview, Collection<InstalledMod> mods)
            throws IOException, InterruptedException, UserException {
        List<InstalledMod> onlyOnPage = mods.stream()
                .filter(mod -> overview.update(mod).filter(version -> !version.file().isDownloadable()).isPresent())
                .toList();
        List<ModVersion> versions = mods.stream()
                .map(overview::update)
                .flatMap(Optional::stream)
                .filter(version -> version.file().isDownloadable())
                .toList();
        if (versions.isEmpty() && !onlyOnPage.isEmpty()) {
            InstalledMod first = onlyOnPage.getFirst();
            throw new PageOnlyException(first.version().projectId(), first.title());
        }
        InstallPlanner planner = new InstallPlanner(catalog, overview.target(), overview.mods());
        onlyOnPage.forEach(planner::leaveOut);
        return planner.plan(versions);
    }

    /**
     * The installed mods that need the given one.
     */
    public static List<InstalledMod> dependents(Overview overview, InstalledMod mod) {
        return !mod.isKnown() ? List.of() : overview.mods().stream()
                .filter(other -> other != mod && other.isKnown() && other.version()
                        .dependencies(ModVersion.Dependency.Type.REQUIRED).stream()
                        .anyMatch(needed -> mod.isProject(needed.projectId()) || needed.matches(mod.version())
                                || QuiltLibraries.replaces(
                                overview.target(),
                                mod.version().projectId(),
                                needed.projectId()
                        )))
                .toList();
    }

    /**
     * Downloads everything first, and changes the server only when all files are complete.
     */
    public void apply(Server server, InstallPlan plan, DoubleConsumer progress) throws Exception {
        for (InstallPlan.Change change : plan.changes()) {
            ModFolder.checkName(change.version().file().name());
        }
        // Fails before the download if the server is running.
        server.whileStopped(() -> null);
        try (Downloads downloads = new Downloads(catalog, plan.size(), progress)) {
            List<ModFolder.Addition> additions = new ArrayList<>();
            List<ModFolder.Entry> removals = new ArrayList<>();
            for (InstallPlan.Change change : plan.changes()) {
                additions.add(downloads.add(change.version()));
                change.replaced().forEach(mod -> removals.add(mod.entry()));
            }
            checkDuplicates(catalog, plan.target(), folder(server), removals, additions);
            server.whileStopped(() -> {
                if (!ModTarget.detect(server.profile()).equals(plan.target())) {
                    throw new UserException("error.catalog.server-changed");
                }
                folder(server).change(removals, additions, null);
                return null;
            });
        }
        try (var _ = LogScope.of(server.profile())) {
            plan.changes().forEach(ServerMods::log);
        }
    }

    /**
     * Mods from different sources cannot always be compared before the download. With one source, they never have to
     * be.
     */
    static void checkDuplicates(
            ModCatalog catalog,
            ModTarget target,
            ModFolder folder,
            Collection<ModFolder.Entry> removals,
            List<ModFolder.Addition> additions
    )
            throws IOException, UserException {
        if (!catalog.isMixed()) {
            return;
        }
        Set<Path> removed = removals.stream().map(ModFolder.Entry::file).collect(Collectors.toSet());
        Map<Path, String> added = new LinkedHashMap<>();
        additions.forEach(addition -> added.put(addition.source(), addition.fileName()));
        DuplicateMods.check(
                target.loader(),
                added,
                folder.files().stream().filter(file -> !removed.contains(file)).toList()
        );
    }

    private static void log(InstallPlan.Change change) {
        String name = change.version().file().name();
        if (change.replaced().isEmpty()) {
            LOG.info("installed the mod {}", name);
            return;
        }
        String replaced = change.replaced().stream()
                .map(ServerMods::logName)
                .collect(Collectors.joining(", "));
        LOG.info("updated a mod to {} from {}", name, replaced);
    }

    public void remove(Server server, InstalledMod mod) throws Exception {
        server.whileStopped(() -> {
            folder(server).change(List.of(mod.entry()), List.of(), null);
            return null;
        });
        try (var _ = LogScope.of(server.profile())) {
            LOG.info("removed the mod {}", logName(mod));
        }
    }

    /**
     * The log file can become public, so it gets only names that a source has published.
     */
    private static String logName(InstalledMod mod) {
        return mod.isKnown() && mod.version().file() != null ? mod.version().file().name()
                : "(not found in any source)";
    }

    static ModFolder folder(Server server) {
        return new ModFolder(ServerLayout.mods(server.profile().directoryPath()));
    }

    /**
     * Verified files in a temporary folder, which is deleted at the end.
     */
    static final class Downloads implements AutoCloseable {

        private final ModCatalog catalog;
        private final Path directory = Files.createTempDirectory("spawnhelm-mods-");
        private final List<Path> files = new ArrayList<>();
        private final long size;
        private final DoubleConsumer progress;
        private long received;

        Downloads(ModCatalog catalog, long size, DoubleConsumer progress) throws IOException {
            this.catalog = catalog;
            this.size = size;
            this.progress = progress;
        }

        ModFolder.Addition add(ModVersion version) throws IOException, InterruptedException, UserException {
            // The name from the internet is not used here, so it does not have to be valid yet.
            Path target = next();
            catalog.download(
                    version,
                    target,
                    count -> {
                        received += count;
                        progress.accept(Math.min(1.0, (double) received / Math.max(1, size)));
                    }
            );
            return new ModFolder.Addition(target, version.file().name());
        }

        Path next() {
            Path file = directory.resolve(files.size() + ".jar");
            files.add(file);
            return file;
        }

        @Override
        public void close() throws IOException {
            for (Path file : files) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(directory);
        }
    }
}
