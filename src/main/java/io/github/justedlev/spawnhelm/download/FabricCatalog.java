package io.github.justedlev.spawnhelm.download;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.justedlev.spawnhelm.UserException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import java.util.zip.ZipException;

/**
 * Downloads Fabric servers from <a href="https://github.com/FabricMC/fabric-meta">Fabric Meta</a>. The file is a small
 * launcher, which downloads the Minecraft server and the Fabric libraries when it starts for the first time.
 */
public final class FabricCatalog implements ServerSource {

    /**
     * The service creates no server files for older loaders, although it lists them.
     */
    private static final String OLDEST_LOADER = "0.12";
    /**
     * The service answers with this instead of 404 if it does not know a part of the address.
     */
    private static final int UNKNOWN_VERSION = 400;

    private final URI service;
    private final VersionCatalog minecraft;
    private final Downloader downloader;

    /**
     * @param minecraft tells which Java version the Minecraft server needs, because Fabric does not
     */
    public FabricCatalog(DownloadSettings settings, VersionCatalog minecraft) {
        this(settings.fabric(), minecraft, settings.stallTimeout());
    }

    FabricCatalog(URI service, VersionCatalog minecraft, Duration stallTimeout) {
        this.service = service;
        this.minecraft = minecraft;
        this.downloader = new Downloader(stallTimeout);
    }

    @Override
    public List<Version> versions() throws IOException, InterruptedException, UserException {
        return downloader.json(service.resolve("v2/versions/game")).valueStream().map(node -> {
            String id = node.path("version").asText();
            return new Version(
                    id,
                    node.path("stable").asBoolean(),
                    service.resolve("v2/versions/loader/" + Downloader.encode(id))
            );
        }).toList();
    }

    /**
     * Each build is a version of the loader, together with the newest stable launcher. The service lists the newest one
     * first and only marks the newest stable one. The older ones were stable too, and the newer ones are not yet.
     */
    @Override
    public List<Build> builds(Version version) throws IOException, InterruptedException, UserException {
        String launcher = newestStableLauncher();
        List<JsonNode> loaders = downloader.json(version.details()).valueStream()
                .map(node -> node.path("loader"))
                .toList();
        int stable = IntStream.range(0, loaders.size())
                .filter(index -> loaders.get(index).path("stable").asBoolean())
                .findFirst()
                .orElseThrow(() -> new IOException("Fabric: no stable loader"));
        return IntStream.range(0, loaders.size())
                .mapToObj(index -> {
                    String loader = loaders.get(index).path("version").asText();
                    return new Build(
                            loader,
                            index >= stable,
                            index == stable,
                            URI.create(
                                    version.details() + "/" + Downloader.encode(loader) + "/" + launcher + "/server/jar"
                            )
                    );
                })
                .filter(build -> MavenInstallers.BY_NUMBER.compare(build.id(), OLDEST_LOADER) >= 0)
                .toList();
    }

    private String newestStableLauncher() throws IOException, InterruptedException, UserException {
        return downloader.json(service.resolve("v2/versions/installer")).valueStream()
                .filter(node -> node.path("stable").asBoolean())
                .findFirst()
                .map(node -> Downloader.encode(node.path("version").asText()))
                .orElseThrow(() -> new IOException("Fabric: no stable installer"));
    }

    @Override
    public Download download(Version version, Build build, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException {
        int javaVersion = minecraft.javaVersion(version.id());
        Path jar = Builds.request(
                version,
                build,
                UNKNOWN_VERSION,
                () -> downloader.server(
                        build.details(),
                        directory,
                        0,
                        file -> isLauncher(file, version.id(), build.id()),
                        progress
                )
        );
        return new Download(jar, javaVersion);
    }

    /**
     * Fabric creates the file for each combination of versions and publishes no checksum for it. This only finds
     * incomplete, damaged, and wrong files.
     */
    private static boolean isLauncher(Path file, String version, String loader) throws IOException {
        Properties settings = new Properties();
        try (JarFile jar = new JarFile(file.toFile())) {
            for (JarEntry entry : Collections.list(jar.entries())) {
                byte[] content;
                try (InputStream input = jar.getInputStream(entry)) {
                    content = input.readAllBytes();
                }
                // JarFile does not compare the content with the checksum in the archive.
                CRC32 checksum = new CRC32();
                checksum.update(content);
                if (checksum.getValue() != entry.getCrc()) {
                    return false;
                }
                if (entry.getName().equals("install.properties")) {
                    settings.load(new ByteArrayInputStream(content));
                }
            }
        } catch (ZipException e) {
            return false;
        }
        return version.equals(settings.getProperty("game-version"))
                && loader.equals(settings.getProperty("fabric-loader-version"));
    }
}
