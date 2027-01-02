package io.github.justedlev.spawnhelm.mods.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.mods.catalog.ModVersion.Dependency;
import io.vavr.control.Try;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.github.justedlev.spawnhelm.mods.catalog.SourceRequests.line;

/**
 * Finds and downloads mods on Modrinth.
 */
final class ModrinthCatalog implements SourceCatalog {

    /**
     * Not configurable, so that a changed address of the service cannot add other sources of files.
     */
    private static final URI FILES = URI.create("https://cdn.modrinth.com/");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9]{1,64}");
    private static final Pattern SHA512 = Pattern.compile("[0-9a-f]{128}");

    private final SourceRequests requests;
    private final URI files;

    ModrinthCatalog(DownloadSettings settings) {
        this(settings.modrinth(), FILES, new Downloader(SourceRequests.USER_AGENT, settings.stallTimeout()));
    }

    ModrinthCatalog(URI api, URI files, Downloader downloader) {
        requests = new SourceRequests(ModSource.MODRINTH, api, downloader);
        this.files = files;
    }

    @Override
    public List<ModProject> search(ModTarget target, String query)
            throws IOException, InterruptedException, UserException {
        List<List<String>> facets = List.of(
                List.of("project_type:mod"),
                target.loaderIds().stream().map(loader -> "categories:" + loader).toList(),
                List.of("versions:" + target.gameVersion()),
                Stream.of(ModSide.values())
                        .filter(ModSide::worksOnServer)
                        .map(side -> "environment:" + side.id())
                        .toList()
        );
        JsonNode result = requests.get(
                "search",
                Map.of(
                        "query",
                        query.trim(),
                        "facets",
                        MAPPER.writeValueAsString(facets),
                        "index",
                        query.isBlank() ? "downloads" : "relevance",
                        "limit",
                        "50"
                )
        );
        return result.path("hits").valueStream()
                .filter(node -> isId(node.path("project_id")))
                .map(node -> project(node, "project_id"))
                .toList();
    }

    @Override
    public Map<ModId, ModProject> projects(Collection<ModId> ids)
            throws IOException, InterruptedException, UserException {
        Map<ModId, ModProject> projects = new HashMap<>();
        for (List<String> batch : batches(ids)) {
            for (JsonNode node : requests.get("projects", Map.of("ids", MAPPER.writeValueAsString(batch)))) {
                if (isId(node.path("id"))) {
                    ModProject project = project(node, "id");
                    projects.put(project.id(), project);
                }
            }
        }
        return projects;
    }

    @Override
    public List<ModVersion> versions(ModId project, ModTarget target)
            throws IOException, InterruptedException, UserException {
        if (!ID.matcher(project.value()).matches()) {
            throw new IOException("Invalid project id");
        }
        JsonNode result = requests.get(
                "project/" + project.value() + "/version",
                Map.of(
                        "loaders",
                        MAPPER.writeValueAsString(target.loaderIds()),
                        "game_versions",
                        MAPPER.writeValueAsString(List.of(target.gameVersion())),
                        "include_changelog",
                        "false"
                )
        );
        return result.valueStream()
                .map(this::version)
                .flatMap(Optional::stream)
                .filter(version -> version.projectId().equals(project) && isInstallable(version, target))
                .sorted(ModVersion.bestFirst(target))
                .toList();
    }

    @Override
    public Map<ModId, ModVersion> versions(Collection<ModId> ids)
            throws IOException, InterruptedException, UserException {
        Map<ModId, ModVersion> versions = new HashMap<>();
        for (List<String> batch : batches(ids)) {
            for (JsonNode node : requests.get("versions", Map.of("ids", MAPPER.writeValueAsString(batch)))) {
                version(node).ifPresent(version -> versions.put(version.id(), version));
            }
        }
        return versions;
    }

    @Override
    public Map<String, ModVersion> identify(Collection<ModFolder.Entry> files)
            throws IOException, InterruptedException, UserException {
        return byChecksum("version_files", files.stream().map(ModFolder.Entry::sha512).toList(), Map.of());
    }

    @Override
    public Map<String, ModVersion> latest(
            Map<String, ModVersion> installed,
            ModTarget target,
            String loader,
            boolean onlyReleases
    )
            throws IOException, InterruptedException, UserException {
        Map<String, Object> options = new HashMap<>(Map.of(
                "loaders",
                List.of(loader),
                "game_versions",
                List.of(target.gameVersion())
        ));
        if (onlyReleases) {
            options.put("version_types", List.of("release"));
        }
        Map<String, ModVersion> versions = byChecksum("version_files/update", installed.keySet(), options);
        versions.values().removeIf(version -> !isInstallable(version, target));
        return versions;
    }

    private Map<String, ModVersion> byChecksum(String path, Collection<String> checksums, Map<String, Object> options)
            throws IOException, InterruptedException, UserException {
        Map<String, ModVersion> versions = new HashMap<>();
        if (checksums.isEmpty()) {
            return versions;
        }
        Map<String, Object> body = new LinkedHashMap<>(options);
        body.put("hashes", checksums);
        body.put("algorithm", "sha512");
        JsonNode result = requests.post(path, body);
        for (String checksum : checksums) {
            version(result.path(checksum)).ifPresent(version -> versions.put(checksum, version));
        }
        return versions;
    }

    @Override
    public void download(ModVersion.File file, Path target, LongConsumer onReceived)
            throws IOException, InterruptedException, UserException {
        requests.download(file, target, onReceived);
    }

    private static boolean isInstallable(ModVersion version, ModTarget target) {
        return version.file() != null && version.fits(target);
    }

    /**
     * Leaves out ids that could change the meaning of a request.
     */
    private static List<List<String>> batches(Collection<ModId> ids) {
        return SourceRequests.batches(ids.stream()
                .map(ModId::value)
                .filter(id -> ID.matcher(id).matches())
                .distinct()
                .toList());
    }

    private static boolean isId(JsonNode node) {
        return node.isTextual() && ID.matcher(node.asText()).matches();
    }

    private static ModProject project(JsonNode node, String idField) {
        return new ModProject(
                new ModId(ModSource.MODRINTH, node.path(idField).asText()),
                line(node.path("title")),
                line(node.path("description")),
                line(node.path("author")),
                node.path("downloads").asLong(),
                // Missing in search results.
                ModProject.repository(node.path("source_url").asText("")).orElse(null),
                List.of()
        );
    }

    /**
     * Returns nothing if the version or its mod has no valid id.
     */
    private Optional<ModVersion> version(JsonNode node) {
        if (!isId(node.path("id")) || !isId(node.path("project_id"))) {
            return Optional.empty();
        }
        List<Dependency> dependencies = node.path("dependencies").valueStream()
                .map(ModrinthCatalog::dependency)
                .toList();
        Instant published = Try.of(() -> Instant.parse(node.path("date_published").asText()))
                .recover(DateTimeParseException.class, e -> Instant.EPOCH)
                .get();
        return Optional.of(new ModVersion(
                id(node.path("id")),
                id(node.path("project_id")),
                line(node.path("version_number")),
                strings(node.path("game_versions")),
                strings(node.path("loaders")),
                ModSide.of(node.path("environment").asText()),
                node.path("version_type").asText().equals("release"),
                published,
                dependencies,
                file(node.path("files")).orElse(null)
        ));
    }

    private static Dependency dependency(JsonNode node) {
        Dependency.Type type = switch (node.path("dependency_type").asText()) {
            case "required" -> Dependency.Type.REQUIRED;
            case "incompatible" -> Dependency.Type.INCOMPATIBLE;
            default -> Dependency.Type.OTHER;
        };
        return new Dependency(id(node.path("project_id")), id(node.path("version_id")), type);
    }

    private static ModId id(JsonNode node) {
        return isId(node) ? new ModId(ModSource.MODRINTH, node.asText()) : null;
    }

    private static Set<String> strings(JsonNode nodes) {
        return nodes.valueStream().map(JsonNode::asText).collect(Collectors.toSet());
    }

    /**
     * Returns the primary file, or the first one if none is marked, as Modrinth recommends. Returns nothing if this
     * file cannot be verified.
     */
    private Optional<ModVersion.File> file(JsonNode nodes) {
        JsonNode selected = nodes.valueStream()
                .filter(node -> node.path("primary").asBoolean())
                .findFirst()
                .orElse(nodes.path(0));
        String checksum = selected.path("hashes").path("sha512").asText().toLowerCase(Locale.ROOT);
        return Try.of(() -> URI.create(selected.path("url").asText()))
                .map(Optional::of)
                .recover(IllegalArgumentException.class, e -> Optional.empty())
                .get()
                .filter(this::isTrusted)
                .filter(uri -> SHA512.matcher(checksum).matches())
                .map(uri -> new ModVersion.File(
                        selected.path("filename").asText(),
                        uri,
                        ModFolder.ALGORITHM,
                        checksum,
                        selected.path("size").asLong()
                ));
    }

    private boolean isTrusted(URI uri) {
        return files.getScheme().equals(uri.getScheme()) && files.getAuthority().equals(uri.getAuthority());
    }
}
