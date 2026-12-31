package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.NeoForgeVersion;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Installs NeoForge servers with the official installers from the
 * <a href="https://maven.neoforged.net">Maven repository of NeoForge</a>.
 *
 * <p>Minecraft 1.20.1 is not offered. NeoForge for it is another artifact with other version numbers, and it runs the
 * same mods as Forge.
 */
public final class NeoForgeCatalog implements ServerSource {

    private static final String BETA = "-beta";

    private final MavenInstallers installers;
    private final VersionCatalog minecraft;

    /**
     * @param minecraft tells which Java version the Minecraft server needs, because NeoForge does not
     */
    public NeoForgeCatalog(DownloadSettings settings, VersionCatalog minecraft) {
        this(settings.neoForge(), minecraft, settings.stallTimeout());
    }

    NeoForgeCatalog(URI repository, VersionCatalog minecraft, Duration stallTimeout) {
        this.installers = new MavenInstallers(new Downloader(stallTimeout), repository, "net/neoforged", "neoforge");
        this.minecraft = minecraft;
    }

    /**
     * The repository lists all builds at once, so the versions already contain them.
     */
    @Override
    public List<Version> versions() throws IOException, InterruptedException, UserException {
        NavigableMap<String, List<String>> builds = installers.versions().stream()
                .filter(build -> NeoForgeVersion.minecraft(build).isPresent())
                .collect(Collectors.groupingBy(
                        build -> NeoForgeVersion.minecraft(build).orElseThrow(),
                        () -> new TreeMap<>(MavenInstallers.BY_NUMBER),
                        Collectors.toList()
                ));
        return builds.descendingMap().entrySet().stream()
                .map(entry -> version(entry.getKey(), entry.getValue()))
                .toList();
    }

    private Version version(String id, List<String> builds) {
        List<Build> offered = Builds.recommendStable(builds.stream()
                // The repository lists the builds in no particular order.
                .sorted(MavenInstallers.BY_NUMBER.reversed())
                .map(build -> new Build(build, !build.endsWith(BETA), false, installers.installer(build)))
                .toList());
        return new Version(id, offered.stream().anyMatch(Build::stable), null, offered);
    }

    @Override
    public Download download(Version version, Build build, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException {
        int javaVersion = minecraft.javaVersion(version.id());
        return new Download(installers.install(version, build, directory, javaVersion, progress), javaVersion);
    }
}
