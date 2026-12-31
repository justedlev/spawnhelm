package io.github.justedlev.spawnhelm.download;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Downloads Purpur servers from the <a href="https://api.purpurmc.org/v2/purpur">Purpur downloads API</a>.
 */
public final class PurpurCatalog implements ServerSource {

    private final URI service;
    private final VersionCatalog minecraft;
    private final Downloader downloader;

    /**
     * @param minecraft tells which Java version the Minecraft server needs, because Purpur does not
     */
    public PurpurCatalog(DownloadSettings settings, VersionCatalog minecraft) {
        this(settings.purpur(), minecraft, settings.stallTimeout());
    }

    PurpurCatalog(URI service, VersionCatalog minecraft, Duration stallTimeout) {
        this.service = service;
        this.minecraft = minecraft;
        this.downloader = new Downloader(stallTimeout);
    }

    /**
     * Versions after the current one of the project are not stable. Only the builds themselves are marked as
     * experimental, which would take a request for each version.
     */
    @Override
    public List<Version> versions() throws IOException, InterruptedException, UserException {
        JsonNode project = downloader.json(service.resolve("v2/purpur"));
        // The service lists the oldest version first.
        List<String> ids = project.path("versions").valueStream().map(JsonNode::asText).toList();
        if (ids.isEmpty()) {
            throw new IOException("Purpur: no versions");
        }
        int current = ids.indexOf(project.at("/metadata/current").asText());
        return IntStream.range(0, ids.size())
                .mapToObj(index -> new Version(
                        ids.get(index),
                        index <= current,
                        service.resolve("v2/purpur/" + Downloader.encode(ids.get(index)))
                ))
                .toList()
                .reversed();
    }

    /**
     * Failed builds have no file. The newest of the others is recommended even if it is experimental, as in the link
     * for the latest build that the service offers.
     */
    @Override
    public List<Build> builds(Version version) throws IOException, InterruptedException, UserException {
        // Without this parameter, the answer does not tell which builds failed or are experimental.
        JsonNode answer;
        try {
            answer = downloader.json(URI.create(version.details() + "?detailed=true"));
        } catch (Downloader.StatusException e) {
            if (e.status() != 404) {
                throw e;
            }
            UserException failure = new UserException("error.download.no-build", version.id());
            failure.initCause(e);
            throw failure;
        }
        List<Build> builds = answer
                .at("/builds/all")
                .valueStream()
                .filter(PurpurCatalog::isSuccessful)
                .map(node -> new Build(
                        node.path("build").asText(),
                        !node.at("/metadata/type").asText().equals("experimental"),
                        false,
                        URI.create(version.details() + "/" + Downloader.encode(node.path("build").asText()))
                ))
                .toList()
                // The service lists the oldest build first.
                .reversed();
        return Builds.requireAny(version, Builds.recommend(builds, 0));
    }

    private static boolean isSuccessful(JsonNode build) {
        return build.path("result").asText().equals("SUCCESS");
    }

    @Override
    public Download download(Version version, Build build, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException {
        JsonNode details = Builds.request(version, build, () -> downloader.json(build.details()));
        if (!isSuccessful(details)) {
            throw new UserException("error.download.build-gone", build.id(), version.id());
        }
        String md5 = details.path("md5").asText("");
        if (md5.isEmpty()) {
            throw new IOException("Purpur: no checksum in " + build.details());
        }
        int javaVersion = minecraft.javaVersion(version.id());
        URI file = URI.create(build.details() + "/download");
        // MD5 is the only checksum the service provides.
        Path jar = Builds.request(
                version,
                build,
                () -> downloader.server(file, directory, 0, Downloader.checksum("MD5", md5), progress)
        );
        return new Download(jar, javaVersion);
    }
}
