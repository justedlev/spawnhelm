package io.github.justedlev.spawnhelm.mods.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.Checksums;
import io.github.justedlev.spawnhelm.model.ModSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Imitates the parts of CurseForge that Spawnhelm uses, on local web servers: one for the API, one where downloads
 * begin, and one that has the files.
 */
final class FakeCurseForge implements AutoCloseable {

    static final String KEY = "$2a$10$secret";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<HttpServer> servers = new ArrayList<>();
    private final URI api;
    private final URI edge;
    private final URI storage;
    private final Map<Integer, Map<String, Object>> mods = new LinkedHashMap<>();
    private final Map<Integer, Map<String, Object>> files = new LinkedHashMap<>();
    private final Map<String, byte[]> contents = new HashMap<>();
    /**
     * The paths that each server was asked for, with the key or "null" at the end.
     */
    final List<String> apiRequests = new CopyOnWriteArrayList<>();
    final List<String> edgeRequests = new CopyOnWriteArrayList<>();
    final List<String> storageRequests = new CopyOnWriteArrayList<>();
    final List<Map<String, String>> searches = new CopyOnWriteArrayList<>();
    int status = 200;
    /**
     * Where downloads are redirected to, or null for the server that has the files.
     */
    URI redirect;

    FakeCurseForge() throws IOException {
        api = start(apiRequests, this::answer).resolve("v1/");
        edge = start(
                edgeRequests,
                exchange -> {
                    URI target = redirect == null ? storage() : redirect;
                    exchange.getResponseHeaders().set(
                            "Location",
                            target.resolve(exchange.getRequestURI().getRawPath()).toString()
                    );
                    exchange.sendResponseHeaders(302, -1);
                }
        );
        storage = start(
                storageRequests,
                exchange -> send(exchange, 200, contents.get(exchange.getRequestURI().getPath()))
        );
    }

    private URI storage() {
        return storage;
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private URI start(List<String> requests, Handler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    String key = exchange.getRequestHeaders().getFirst("x-api-key");
                    requests.add(exchange.getRequestURI().getPath() + " " + key);
                    handler.handle(exchange);
                    exchange.close();
                }
        );
        server.start();
        servers.add(server);
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    SourceCatalog source(ModSources sources) {
        return new CurseForgeCatalog(
                Configuration.defaults().downloads(),
                sources,
                api,
                Map.of(edge, true, storage, false)
        );
    }

    static ModId id(int value) {
        return new ModId(ModSource.CURSEFORGE, "" + value);
    }

    /**
     * Describes a mod. Files create their mod with the title "Mod" and its id, if it does not exist.
     */
    void mod(int id, String title, String repository) {
        mods.put(
                id,
                new HashMap<>(Map.of(
                        "id",
                        id,
                        "name",
                        title,
                        "summary",
                        "Does something",
                        "authors",
                        List.of(Map.of("name", "B")),
                        "downloadCount",
                        7,
                        "links",
                        Map.of("sourceUrl", repository)
                ))
        );
    }

    /**
     * A release for Fabric and Minecraft 1.21.1. Newer files must have higher ids, as on CurseForge.
     */
    File file(int id, int mod) {
        return file(id, mod, ("content of " + id).getBytes(StandardCharsets.UTF_8));
    }

    File file(int id, int mod, byte[] content) {
        return new File(id, mod, content);
    }

    final class File {

        private final Map<String, Object> json = new LinkedHashMap<>();
        private final List<Object> dependencies = new ArrayList<>();
        final byte[] content;

        private File(int id, int mod, byte[] content) {
            this.content = content;
            String path = "/files/" + id + "/mod [" + id + "].jar";
            contents.put(path, content);
            json.put("id", id);
            json.put("modId", mod);
            json.put("displayName", "f" + id);
            json.put("fileName", "mod-" + id + ".jar");
            json.put("releaseType", 1);
            json.put("fileDate", String.format("2026-02-%02dT10:00:00.5Z", files.size() + 1));
            json.put("fileLength", content.length);
            json.put("gameVersions", List.of("1.21.1", "Fabric"));
            json.put("hashes", List.of(Map.of("algo", 2, "value", "00"), Map.of("algo", 1, "value", sha1(content))));
            // CurseForge does not encode the names of the files.
            json.put("downloadUrl", edge.resolve("/") + path.substring(1));
            json.put("fileFingerprint", fingerprint(content));
            json.put("dependencies", dependencies);
            files.put(id, json);
            if (!mods.containsKey(mod)) {
                mod(mod, "Mod " + mod, "");
            }
        }

        File with(String field, Object value) {
            json.put(field, value);
            return this;
        }

        File needs(int mod, int type) {
            dependencies.add(Map.of("modId", mod, "relationType", type));
            return this;
        }
    }

    private static String sha1(byte[] content) {
        var digest = Checksums.digest("SHA-1");
        digest.update(content);
        return Checksums.finish(digest);
    }

    private static long fingerprint(byte[] content) {
        try {
            Path file = Files.createTempFile("spawnhelm-fingerprint", ".jar");
            try {
                return Fingerprint.of(Files.write(file, content));
            } finally {
                Files.delete(file);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void answer(HttpExchange exchange) throws IOException {
        if (status != 200) {
            send(exchange, status, new byte[0]);
            return;
        }
        String path = exchange.getRequestURI().getPath().replaceFirst("^/v1/", "");
        JsonNode request = MAPPER.readTree(exchange.getRequestBody());
        Object data = switch (path) {
            case "mods/search" -> {
                searches.add(query(exchange));
                yield List.copyOf(mods.values());
            }
            case "mods" -> numbers(request.path("modIds")).filter(mods::containsKey).map(this::withIndexes).toList();
            case "mods/files" -> numbers(request.path("fileIds")).filter(files::containsKey).map(files::get).toList();
            case "fingerprints/432" -> Map.of("exactMatches", matches(request.path("fingerprints")));
            // Deliberately ignores the requested loader and game version: the client must check them itself.
            default -> filesOf(Integer.parseInt(path.split("/")[1]));
        };
        send(exchange, 200, MAPPER.writeValueAsBytes(Map.of("data", data)));
    }

    private Map<String, Object> withIndexes(Integer mod) {
        Map<String, Object> result = new HashMap<>(mods.get(mod));
        result.put(
                "latestFilesIndexes",
                filesOf(mod).stream()
                        .map(file -> Map.of(
                                "gameVersion",
                                ((List<?>) file.get("gameVersions")).get(0),
                                "fileId",
                                file.get("id"),
                                "releaseType",
                                file.get("releaseType"),
                                "modLoader",
                                4
                        ))
                        .toList()
        );
        return result;
    }

    private List<Map<String, Object>> filesOf(int mod) {
        return files.values().stream().filter(file -> file.get("modId").equals(mod)).toList();
    }

    private List<Object> matches(JsonNode fingerprints) {
        List<Long> wanted = fingerprints.valueStream().map(JsonNode::asLong).toList();
        return files.values().stream()
                .filter(file -> wanted.contains((Long) file.get("fileFingerprint")))
                .<Object>map(file -> Map.of("id", file.get("modId"), "file", file))
                .toList();
    }

    private static Stream<Integer> numbers(JsonNode nodes) {
        return nodes.valueStream().map(JsonNode::asInt);
    }

    private static Map<String, String> query(HttpExchange exchange) {
        return Arrays.stream(exchange.getRequestURI().getRawQuery().split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(part -> part[0], part -> URLDecoder.decode(part[1], StandardCharsets.UTF_8)));
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        servers.forEach(server -> server.stop(0));
    }
}
