package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.model.ModSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Finds and downloads mods in the sources that are turned on. The others never receive a request.
 */
public final class ModCatalog {

    private final ModSources sources;
    private final Map<ModSource, SourceCatalog> catalogs;

    /**
     * @param projects the same mod from several sources appears once
     * @param failures why some sources are missing
     */
    public record SearchResult(List<ModProject> projects, Map<ModSource, Exception> failures) {
    }

    /**
     * A question for one source.
     */
    interface Question<T> {
        T ask(ModSource source, SourceCatalog catalog) throws IOException, InterruptedException, UserException;
    }

    public ModCatalog(DownloadSettings settings, ModSources sources) {
        this(
                sources,
                Map.of(
                        ModSource.MODRINTH,
                        new ModrinthCatalog(settings),
                        ModSource.CURSEFORGE,
                        new CurseForgeCatalog(settings, sources)
                )
        );
    }

    ModCatalog(ModSources sources, Map<ModSource, SourceCatalog> catalogs) {
        this.sources = sources;
        this.catalogs = catalogs;
    }

    /**
     * The sources that are turned on.
     */
    public Set<ModSource> sources() {
        return sources.enabled();
    }

    /**
     * Whether a mod can come from a source where the same mod has another id.
     */
    boolean isMixed() {
        return sources().size() > 1;
    }

    /**
     * Searches in these sources, as far as they are turned on.
     */
    public SearchResult search(ModTarget target, String query, Set<ModSource> wanted)
            throws IOException, InterruptedException, UserException {
        SourceFailures failures = new SourceFailures();
        Map<ModSource, List<ModProject>> found = ask(
                sources().stream().filter(wanted::contains).toList(),
                failures,
                (source, catalog) -> catalog.search(target, query)
        );
        if (found.values().stream().filter(projects -> !projects.isEmpty()).count() > 1) {
            // The search of Modrinth does not tell where the source code is, which is needed to compare the mods.
            Map<ModId, ModProject> details = projects(
                    found.values().stream()
                            .flatMap(List::stream)
                            .map(ModProject::id)
                            .filter(id -> id.source() == ModSource.MODRINTH)
                            .toList(),
                    failures
            );
            found.replaceAll((source, projects) -> projects.stream()
                    .map(project -> details.containsKey(project.id())
                            ? project.withRepository(details.get(project.id()).repository()) : project)
                    .toList());
        }
        return new SearchResult(merge(alternate(List.copyOf(found.values()))), failures.all());
    }

    /**
     * Takes one element of each list in turn, so that every source appears at the top.
     */
    static <T> List<T> alternate(List<List<T>> lists) {
        int longest = lists.stream().mapToInt(List::size).max().orElse(0);
        return IntStream.range(0, longest)
                .boxed()
                .flatMap(i -> lists.stream()
                        .filter(list -> list.size() > i)
                        .map(list -> list.get(i)))
                .toList();
    }

    /**
     * Shows a mod of several sources once, as the one from the preferred source.
     */
    private static List<ModProject> merge(List<ModProject> projects) {
        List<ModProject> merged = new ArrayList<>();
        for (ModProject project : projects) {
            int known = IntStream.range(0, merged.size())
                    .filter(i -> merged.get(i).others().isEmpty() && merged.get(i).isSame(project))
                    .findFirst()
                    .orElse(-1);
            if (known < 0) {
                merged.add(project);
                continue;
            }
            ModProject other = merged.get(known);
            boolean isPreferred = project.id().source().compareTo(other.id().source()) < 0;
            merged.set(
                    known,
                    isPreferred ? project.withOthers(List.of(other.id())) : other.withOthers(List.of(project.id()))
            );
        }
        return List.copyOf(merged);
    }

    Map<ModId, ModProject> projects(Collection<ModId> ids) throws IOException, InterruptedException, UserException {
        Map<ModId, ModProject> projects = new HashMap<>();
        for (Map.Entry<ModSource, List<ModId>> part : bySource(ids).entrySet()) {
            projects.putAll(catalog(part.getKey()).projects(part.getValue()));
        }
        return projects;
    }

    /**
     * Leaves out the mods of sources that fail.
     */
    Map<ModId, ModProject> projects(Collection<ModId> ids, SourceFailures failures)
            throws IOException, InterruptedException, UserException {
        Map<ModSource, List<ModId>> parts = bySource(ids);
        Map<ModId, ModProject> projects = new HashMap<>();
        ask(parts.keySet(), failures, (source, catalog) -> catalog.projects(parts.get(source)))
                .values()
                .forEach(projects::putAll);
        return projects;
    }

    private static Map<ModSource, List<ModId>> bySource(Collection<ModId> ids) {
        return ids.stream().collect(Collectors.groupingBy(
                ModId::source,
                () -> new EnumMap<>(ModSource.class),
                Collectors.toList()
        ));
    }

    List<ModVersion> versions(ModId project, ModTarget target)
            throws IOException, InterruptedException, UserException {
        return catalog(project.source()).versions(project, target);
    }

    Map<ModId, ModVersion> versions(Collection<ModId> ids) throws IOException, InterruptedException, UserException {
        Map<ModId, ModVersion> versions = new HashMap<>();
        for (Map.Entry<ModSource, List<ModId>> part : bySource(ids).entrySet()) {
            versions.putAll(catalog(part.getKey()).versions(part.getValue()));
        }
        return versions;
    }

    void download(ModVersion version, Path target, LongConsumer onReceived)
            throws IOException, InterruptedException, UserException {
        catalog(version.projectId().source()).download(version.file(), target, onReceived);
    }

    /**
     * Asks all sources that are turned on and have not failed before.
     */
    <T> Map<ModSource, T> askAll(SourceFailures failures, Question<T> question)
            throws IOException, InterruptedException, UserException {
        return ask(sources(), failures, question);
    }

    /**
     * Asks one source after the other, and goes on if some of them fail.
     *
     * @throws IOException   if all sources that are turned on have failed
     * @throws UserException if all sources have failed or none is turned on
     */
    private <T> Map<ModSource, T> ask(Collection<ModSource> wanted, SourceFailures failures, Question<T> question)
            throws IOException, InterruptedException, UserException {
        // The user can change them in the meantime.
        Set<ModSource> enabled = sources();
        if (enabled.isEmpty()) {
            throw new UserException("error.catalog.no-sources");
        }
        Map<ModSource, T> answers = new EnumMap<>(ModSource.class);
        for (ModSource source : wanted) {
            if (failures.contains(source)) {
                continue;
            }
            try {
                answers.put(source, question.ask(source, catalog(source)));
            } catch (IOException | UserException e) {
                failures.add(source, e);
            }
        }
        failures.throwIfAllFailed(enabled);
        return answers;
    }

    private SourceCatalog catalog(ModSource source) throws UserException {
        if (!sources().contains(source)) {
            throw new UserException("error.catalog.source-off", source.title());
        }
        return catalogs.get(source);
    }
}
