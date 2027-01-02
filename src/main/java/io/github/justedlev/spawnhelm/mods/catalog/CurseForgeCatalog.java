package io.github.justedlev.spawnhelm.mods.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.files.Checksums;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.mods.catalog.ModVersion.Dependency;
import io.vavr.control.Try;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static io.github.justedlev.spawnhelm.mods.catalog.SourceRequests.line;

/**
 * Finds and downloads mods on CurseForge, with the key of the user.
 */
final class CurseForgeCatalog implements SourceCatalog {

    /**
     * Not configurable, because the key of the user is sent there.
     */
    private static final URI API = URI.create("https://api.curseforge.com/v1/");
    /**
     * The file servers, and whether they get the key. Downloads begin at the first one, which redirects to others.
     */
    private static final Map<URI, Boolean> FILES = Map.of(
            URI.create("https://edge.forgecdn.net/"),
            true,
            URI.create("https://mediafilez.forgecdn.net/"),
            false,
            URI.create("https://media.forgecdn.net/"),
            false
    );
    private static final String MINECRAFT = "432";
    private static final String MODS = "6";
    private static final int PAGE = 50;
    /**
     * The numbers of the mod loaders.
     */
    private static final Map<String, Integer> LOADERS = Map.of("forge", 1, "fabric", 4, "quilt", 5, "neoforge", 6);
    /**
     * Versions that had only Forge, so the files for them often do not name it.
     */
    private static final Pattern ONLY_FORGE = Pattern.compile("1\\.(\\d|1[0-3])(\\.\\d+)?");
    private static final Pattern ID = Pattern.compile("[1-9]\\d{0,9}");
    private static final Pattern SHA1 = Pattern.compile("[0-9a-f]{40}");
    private static final int SORT_BY_DOWNLOADS = 6;
    private static final int SORT_BY_RELEVANCE = 13;
    private static final int RELEASE = 1;
    private static final int HASH_SHA1 = 1;
    private static final int REQUIRED = 3;
    private static final int INCOMPATIBLE = 5;

    private final SourceRequests requests;
    private final URI api;
    private final Map<URI, Boolean> files;
    private final ModSources sources;

    CurseForgeCatalog(DownloadSettings settings, ModSources sources) {
        this(settings, sources, API, FILES);
    }

    CurseForgeCatalog(DownloadSettings settings, ModSources sources, URI api, Map<URI, Boolean> files) {
        this.api = api;
        this.files = files;
        this.sources = sources;
        requests = new SourceRequests(
                ModSource.CURSEFORGE,
                api,
                new Downloader(SourceRequests.USER_AGENT, settings.stallTimeout(), this::headers)
        );
    }

    /**
     * Sends the key only to the addresses that need it, and refuses all that do not belong to CurseForge.
     */
    private Map<String, String> headers(URI uri) throws IOException, UserException {
        boolean needsKey = isSameServer(api, uri) || fileServer(uri)
                .orElseThrow(() -> new IOException("This address does not belong to CurseForge: " + uri.getHost()));
        return needsKey ? Map.of("x-api-key", sources.requireKey()) : Map.of();
    }

    private Optional<Boolean> fileServer(URI uri) {
        return files.entrySet().stream()
                .filter(server -> isSameServer(server.getKey(), uri))
                .map(Map.Entry::getValue)
                .findFirst();
    }

    private static boolean isSameServer(URI server, URI uri) {
        return server.getScheme().equals(uri.getScheme()) && server.getAuthority().equals(uri.getAuthority());
    }

    @Override
    public List<ModProject> search(ModTarget target, String query)
            throws IOException, InterruptedException, UserException {
        List<List<ModProject>> found = new ArrayList<>();
        for (String loader : target.loaderIds()) {
            Map<String, String> parameters = new HashMap<>(files(target, loader));
            parameters.put("gameId", MINECRAFT);
            parameters.put("classId", MODS);
            parameters.put("searchFilter", query.trim());
            parameters.put("sortField", "" + (query.isBlank() ? SORT_BY_DOWNLOADS : SORT_BY_RELEVANCE));
            parameters.put("sortOrder", "desc");
            found.add(requests.get("mods/search", parameters).path("data").valueStream()
                    .filter(node -> isId(node.path("id")))
                    .map(CurseForgeCatalog::project)
                    .toList());
        }
        return ModCatalog.alternate(found).stream().distinct().toList();
    }

    private static Map<String, String> files(ModTarget target, String loader) {
        return Map.of(
                "gameVersion",
                target.gameVersion(),
                "modLoaderType",
                LOADERS.get(loader).toString(),
                "pageSize",
                "" + PAGE
        );
    }

    @Override
    public Map<ModId, ModProject> projects(Collection<ModId> ids)
            throws IOException, InterruptedException, UserException {
        return mods(ids).stream()
                .map(CurseForgeCatalog::project)
                .collect(Collectors.toMap(ModProject::id, project -> project, (first, second) -> first));
    }

    private List<JsonNode> mods(Collection<ModId> ids) throws IOException, InterruptedException, UserException {
        return byIds("mods", "modIds", ids);
    }

    private List<JsonNode> byIds(String path, String field, Collection<ModId> ids)
            throws IOException, InterruptedException, UserException {
        List<JsonNode> found = new ArrayList<>();
        for (List<Long> batch : SourceRequests.batches(ids.stream()
                .map(ModId::value)
                .filter(id -> ID.matcher(id).matches())
                .map(Long::valueOf)
                .distinct()
                .toList())) {
            requests.post(path, Map.of(field, batch)).path("data").valueStream()
                    .filter(node -> isId(node.path("id")))
                    .forEach(found::add);
        }
        return found;
    }

    @Override
    public List<ModVersion> versions(ModId project, ModTarget target)
            throws IOException, InterruptedException, UserException {
        if (!ID.matcher(project.value()).matches()) {
            throw new IOException("Invalid project id");
        }
        Map<ModId, ModVersion> versions = new LinkedHashMap<>();
        for (String loader : target.loaderIds()) {
            requests.get("mods/" + project.value() + "/files", files(target, loader)).path("data").valueStream()
                    .map(this::version)
                    .flatMap(Optional::stream)
                    .filter(version -> version.projectId().equals(project) && isInstallable(version, target))
                    .forEach(version -> versions.put(version.id(), version));
        }
        return versions.values().stream().sorted(ModVersion.bestFirst(target)).toList();
    }

    @Override
    public Map<ModId, ModVersion> versions(Collection<ModId> ids)
            throws IOException, InterruptedException, UserException {
        return byIds("mods/files", "fileIds", ids).stream()
                .map(this::version)
                .flatMap(Optional::stream)
                .collect(Collectors.toMap(ModVersion::id, version -> version, (first, second) -> first));
    }

    /**
     * CurseForge searches by fingerprints, which different files can share, so the SHA-1 checksum must be right too.
     */
    @Override
    public Map<String, ModVersion> identify(Collection<ModFolder.Entry> entries)
            throws IOException, InterruptedException, UserException {
        Map<Long, List<ModFolder.Entry>> byFingerprint = new LinkedHashMap<>();
        for (ModFolder.Entry entry : entries) {
            byFingerprint.computeIfAbsent(Fingerprint.of(entry.file()), key -> new ArrayList<>()).add(entry);
        }
        Map<String, ModVersion> versions = new HashMap<>();
        for (List<Long> batch : SourceRequests.batches(List.copyOf(byFingerprint.keySet()))) {
            JsonNode matches = requests.post("fingerprints/" + MINECRAFT, Map.of("fingerprints", batch))
                    .path("data").path("exactMatches");
            for (JsonNode match : matches) {
                JsonNode file = match.path("file");
                Optional<ModVersion> version = version(file);
                for (ModFolder.Entry entry : byFingerprint.getOrDefault(fingerprint(file), List.of())) {
                    if (version.isPresent() && Checksums.of(entry.file(), "SHA-1").equals(sha1(file))) {
                        versions.putIfAbsent(entry.sha512(), version.get());
                    }
                }
            }
        }
        return versions;
    }

    @Override
    public Map<String, ModVersion> latest(
            Map<String, ModVersion> installed,
            ModTarget target,
            String loader,
            boolean onlyReleases
    )
            throws IOException, InterruptedException, UserException {
        Map<ModId, ModId> newest = new HashMap<>();
        for (JsonNode mod : mods(installed.values().stream().map(ModVersion::projectId).toList())) {
            newestFile(mod.path("latestFilesIndexes"), target, loader, onlyReleases)
                    .ifPresent(file -> newest.put(id(mod.path("id")), id(file)));
        }
        Map<ModId, ModVersion> versions = versions(newest.values());
        Map<String, ModVersion> latest = new HashMap<>();
        installed.forEach((checksum, current) -> Optional.ofNullable(newest.get(current.projectId()))
                .map(versions::get)
                .filter(version -> isInstallable(version, target))
                .ifPresent(version -> latest.put(checksum, version)));
        return latest;
    }

    /**
     * Newer files have higher ids.
     */
    private static OptionalLong newestFile(JsonNode indexes, ModTarget target, String loader, boolean onlyReleases) {
        boolean unnamed = loader.equals("forge") && ONLY_FORGE.matcher(target.gameVersion()).matches();
        return indexes.valueStream()
                .filter(index -> index.path("gameVersion").asText().equals(target.gameVersion()))
                .filter(index -> index.path("modLoader").asInt() == LOADERS.get(loader)
                        || unnamed && index.path("modLoader").asInt() == 0)
                .filter(index -> !onlyReleases || index.path("releaseType").asInt() == RELEASE)
                .map(index -> index.path("fileId"))
                .filter(CurseForgeCatalog::isId)
                .mapToLong(JsonNode::asLong)
                .max();
    }

    @Override
    public void download(ModVersion.File file, Path target, LongConsumer onReceived)
            throws IOException, InterruptedException, UserException {
        requests.download(file, target, onReceived);
    }

    private static boolean isInstallable(ModVersion version, ModTarget target) {
        return version.file() != null && version.fits(target);
    }

    private static boolean isId(JsonNode node) {
        return node.isIntegralNumber() && ID.matcher(node.asText()).matches();
    }

    private static ModId id(JsonNode node) {
        return id(node.asLong());
    }

    private static ModId id(long value) {
        return new ModId(ModSource.CURSEFORGE, Long.toString(value));
    }

    private static ModProject project(JsonNode node) {
        return new ModProject(
                id(node.path("id")),
                line(node.path("name")),
                line(node.path("summary")),
                line(node.path("authors").path(0).path("name")),
                node.path("downloadCount").asLong(),
                ModProject.repository(node.path("links").path("sourceUrl").asText("")).orElse(null),
                List.of()
        );
    }

    /**
     * Returns nothing if the file or its mod has no valid id.
     */
    private Optional<ModVersion> version(JsonNode node) {
        if (!isId(node.path("id")) || !isId(node.path("modId"))) {
            return Optional.empty();
        }
        // One list for Minecraft versions, mod loaders, sides, and Java versions.
        Set<String> names = node.path("gameVersions").valueStream().map(JsonNode::asText).collect(Collectors.toSet());
        Instant published = Try.of(() -> Instant.parse(node.path("fileDate").asText()))
                .recover(DateTimeParseException.class, e -> Instant.EPOCH)
                .get();
        return Optional.of(new ModVersion(
                id(node.path("id")),
                id(node.path("modId")),
                line(node.path("displayName")),
                names,
                loaders(names),
                side(names),
                node.path("releaseType").asInt() == RELEASE,
                published,
                node.path("dependencies").valueStream()
                        .filter(dependency -> isId(dependency.path("modId")))
                        .map(CurseForgeCatalog::dependency)
                        .toList(),
                file(node).orElse(null)
        ));
    }

    private static Set<String> loaders(Set<String> names) {
        Set<String> loaders = names.stream()
                .map(name -> name.toLowerCase(Locale.ROOT))
                .filter(LOADERS::containsKey)
                .collect(Collectors.toSet());
        boolean unnamed = loaders.isEmpty() && names.stream().anyMatch(name -> ONLY_FORGE.matcher(name).matches());
        return unnamed ? Set.of("forge") : loaders;
    }

    /**
     * Authors do not have to choose a side. If they choose both, this does not tell whether players need the mod.
     */
    private static ModSide side(Set<String> names) {
        boolean client = names.contains("Client");
        boolean server = names.contains("Server");
        if (client == server) {
            return ModSide.UNKNOWN;
        }
        return client ? ModSide.CLIENT_ONLY : ModSide.SERVER_ONLY;
    }

    private static Dependency dependency(JsonNode node) {
        Dependency.Type type = switch (node.path("relationType").asInt()) {
            case REQUIRED -> Dependency.Type.REQUIRED;
            case INCOMPATIBLE -> Dependency.Type.INCOMPATIBLE;
            default -> Dependency.Type.OTHER;
        };
        return new Dependency(id(node.path("modId")), null, type);
    }

    private static long fingerprint(JsonNode file) {
        return file.path("fileFingerprint").asLong();
    }

    private static String sha1(JsonNode file) {
        return file.path("hashes").valueStream()
                .filter(hash -> hash.path("algo").asInt() == HASH_SHA1)
                .map(hash -> hash.path("value").asText().toLowerCase(Locale.ROOT))
                .findFirst()
                .orElse("");
    }

    /**
     * Returns nothing if the file cannot be verified. Without an address, its author allows downloads only from the
     * page.
     */
    private Optional<ModVersion.File> file(JsonNode node) {
        String checksum = sha1(node);
        String address = node.path("downloadUrl").asText("");
        if (!SHA1.matcher(checksum).matches() || node.path("isServerPack").asBoolean()) {
            return Optional.empty();
        }
        Optional<URI> uri = address(address).filter(valid -> fileServer(valid).isPresent());
        if (uri.isEmpty() && !address.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ModVersion.File(
                node.path("fileName").asText(),
                uri.orElse(null),
                "SHA-1",
                checksum,
                node.path("fileLength").asLong()
        ));
    }

    /**
     * File names can contain characters that an address must not, such as spaces and brackets.
     */
    private static Optional<URI> address(String text) {
        String[] parts = text.split("/", 4);
        if (parts.length < 4) {
            return Optional.empty();
        }
        return Try.of(() -> new URI(text))
                .recoverWith(
                        URISyntaxException.class,
                        e -> Try.of(() -> new URI(parts[0].replace(":", ""), parts[2], "/" + parts[3], null, null))
                )
                .map(Optional::of)
                .recover(URISyntaxException.class, e -> Optional.empty())
                .get();
    }
}
