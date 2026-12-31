package io.github.justedlev.spawnhelm.download;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.justedlev.spawnhelm.UserException;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Downloads servers of Paper and Folia from the
 * <a href="https://docs.papermc.io/misc/downloads-service/">PaperMC downloads service</a>.
 */
public final class PaperCatalog implements ServerSource {

    // The other interface of the service does not list which versions have stable builds, so it would take a request
    // for each version. Paper, the larger project, has about 70 versions, and the service returns up to 100 at once.
    private static final String VERSIONS = """
            query($project: String!) {
              project(key: $project) {
                versions(first: 100, orderBy: {direction: DESC}) {
                  nodes {
                    key
                    stable: builds(filterBy: {channels: [STABLE, RECOMMENDED]}, first: 1, orderBy: {direction: DESC}) {
                      nodes { number }
                    }
                    latest: builds(first: 1, orderBy: {direction: DESC}) {
                      nodes { number }
                    }
                  }
                }
              }
            }
            """;

    /**
     * The channels of builds for normal use. The others are for experimental builds.
     */
    private static final Set<String> STABLE = Set.of("STABLE", "RECOMMENDED");

    /**
     * A project of PaperMC that provides servers.
     */
    @RequiredArgsConstructor
    public enum Project {
        PAPER("paper", "Paper"), FOLIA("folia", "Folia");

        private final String key;
        private final String title;
    }

    private final Project project;
    private final URI service;
    private final Downloader downloader;

    public PaperCatalog(Project project, DownloadSettings settings) {
        this(project, settings.paper(), settings.stallTimeout());
    }

    PaperCatalog(Project project, URI service, Duration stallTimeout) {
        this.project = project;
        this.service = service;
        this.downloader = new Downloader(stallTimeout);
    }

    /**
     * A version is stable if it has a stable build.
     */
    @Override
    public List<Version> versions() throws IOException, InterruptedException, UserException {
        ObjectNode query = JsonNodeFactory.instance.objectNode().put("query", VERSIONS);
        query.putObject("variables").put("project", project.key);
        JsonNode answer = downloader.post(service.resolve("graphql"), query);
        JsonNode nodes = answer.at("/data/project/versions/nodes");
        if (!nodes.isArray()) {
            // The service reports a rejected query as a successful request.
            throw new IOException(project.title + ": " + answer.at("/errors/0/message").asText("unknown answer"));
        }
        return nodes.valueStream().map(this::version).flatMap(Optional::stream).toList();
    }

    /**
     * Returns nothing for a version without builds.
     */
    private Optional<Version> version(JsonNode node) {
        String id = node.path("key").asText();
        return Optional.of(node)
                .filter(version -> version.at("/latest/nodes").has(0))
                .map(version -> new Version(
                        id,
                        version.at("/stable/nodes").has(0),
                        service.resolve("v3/projects/" + project.key + "/versions/" + Downloader.encode(id))
                ));
    }

    @Override
    public List<Build> builds(Version version) throws IOException, InterruptedException, UserException {
        JsonNode answer = downloader.json(URI.create(version.details() + "/builds"));
        return Builds.requireAny(version, Builds.recommendStable(answer.valueStream()
                .sorted(Comparator.comparingInt((JsonNode node) -> node.path("id").asInt()).reversed())
                .map(node -> new Build(
                        node.path("id").asText(),
                        STABLE.contains(node.path("channel").asText()),
                        false,
                        URI.create(version.details() + "/builds/" + node.path("id").asInt())
                ))
                .toList()));
    }

    @Override
    public Download download(Version version, Build build, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException {
        int javaVersion = downloader.json(version.details())
                .at("/version/java/version/minimum").asInt(0);
        JsonNode server = Builds.request(version, build, () -> downloader.json(build.details()))
                .path("downloads")
                .path("server:default");
        if (server.isMissingNode()) {
            throw new IOException(project.title + ": no server in " + build.details());
        }
        Path jar = downloader.server(
                URI.create(server.path("url").asText()),
                directory,
                server.path("size").asLong(),
                Downloader.checksum("SHA-256", server.at("/checksums/sha256").asText()),
                progress
        );
        return new Download(jar, javaVersion);
    }
}
