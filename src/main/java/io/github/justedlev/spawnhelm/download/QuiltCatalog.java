package io.github.justedlev.spawnhelm.download;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Installs Quilt servers with the official installer, which <a href="https://meta.quiltmc.org">Quilt Meta</a> lists.
 * The installer downloads the Quilt loader and its libraries, and creates the file that starts them.
 */
public final class QuiltCatalog implements ServerSource {

    private static final String LAUNCHER = "quilt-server-launch.jar";
    /**
     * Where the installer puts the loader. The folder in it is the version.
     */
    private static final String LOADERS = "libraries/org/quiltmc/quilt-loader";

    private final URI service;
    private final VersionCatalog minecraft;
    private final Downloader downloader;

    /**
     * @param minecraft provides the Minecraft server, which Quilt starts
     */
    public QuiltCatalog(DownloadSettings settings, VersionCatalog minecraft) {
        this(settings.quilt(), minecraft, settings.stallTimeout());
    }

    QuiltCatalog(URI service, VersionCatalog minecraft, Duration stallTimeout) {
        this.service = service;
        this.minecraft = minecraft;
        this.downloader = new Downloader(stallTimeout);
    }

    @Override
    public List<Version> versions() throws IOException, InterruptedException, UserException {
        return downloader.json(service.resolve("v3/versions/game")).valueStream().map(node -> {
            String id = node.path("version").asText();
            return new Version(
                    id,
                    node.path("stable").asBoolean(),
                    service.resolve("v3/versions/loader/" + Downloader.encode(id))
            );
        }).toList();
    }

    /**
     * Each build is a version of the loader. The list for a version of Minecraft has no order, so the order comes from
     * the list of all loaders. The installer uses that one too if it has to choose, and takes the first stable one.
     */
    @Override
    public List<Build> builds(Version version) throws IOException, InterruptedException, UserException {
        Set<String> fitting = downloader.json(version.details()).valueStream()
                .map(node -> node.at("/loader/version").asText())
                .collect(Collectors.toSet());
        JsonNode loaders = downloader.json(service.resolve("v3/versions/loader"));
        List<Build> builds = Builds.recommendStable(loaders.valueStream()
                .map(node -> node.path("version").asText())
                .filter(fitting::contains)
                .map(loader -> new Build(
                        loader,
                        isStable(loader),
                        false,
                        URI.create(version.details() + "/" + Downloader.encode(loader))
                ))
                .toList());
        return Builds.requireAny(version, builds);
    }

    private static boolean isStable(String version) {
        return !version.contains("-");
    }

    @Override
    public Download download(Version version, Build build, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException {
        Version game = minecraft.versions().stream()
                .filter(item -> item.id().equals(version.id()))
                .findFirst()
                .orElseThrow(() -> new UserException("error.download.no-server", version.id()));
        // Otherwise, the installer would fail with a message that is not meant for users.
        Builds.request(version, build, () -> downloader.json(build.details()));
        JsonNode installer = newest(downloader.json(service.resolve("v3/versions/installer")));
        return Installation.create(
                directory,
                installation -> {
                    // The installer could download Minecraft too, but it would not notice a damaged file.
                    Download server = minecraft.download(game, null, directory, progress);
                    downloader.file(
                            URI.create(installer.path("url").asText()),
                            installation.installer(),
                            installer.path("file_size").asLong(),
                            Downloader.checksum("SHA-256", installer.path("hashes").path("sha256").asText()),
                            progress
                    );
                    progress.installing();
                    // The exit code is 0 even after a failure. The launcher is created last, when all libraries are there.
                    Path launcher = directory.resolve(LAUNCHER);
                    Path loader = directory.resolve(LOADERS).resolve(build.id());
                    Path start = installation.run(
                            List.of("install", "server", version.id(), build.id(), "--install-dir=."),
                            () -> Optional.of(launcher)
                                    .filter(Files::isRegularFile)
                                    .filter(file -> Files.isDirectory(loader))
                    );
                    return new Download(start, server.javaVersion());
                }
        );
    }

    /**
     * The service lists the newest version first.
     */
    private static JsonNode newest(JsonNode installers) throws IOException {
        return installers.valueStream()
                .filter(node -> isStable(node.path("version").asText()))
                .findFirst()
                .orElseThrow(() -> new IOException("Quilt: no stable installer"));
    }
}
