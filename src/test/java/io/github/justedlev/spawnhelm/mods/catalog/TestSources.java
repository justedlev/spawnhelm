package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.files.KeyFile;
import io.github.justedlev.spawnhelm.model.ModSource;
import lombok.Getter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Local imitations of both sources, for tests of the interface. Each has one mod for Fabric and Minecraft 1.21.1, and
 * the one on CurseForge can only be downloaded from its page.
 */
public final class TestSources implements AutoCloseable {

    private final FakeModrinth modrinth = new FakeModrinth();
    private final FakeCurseForge curseForge = new FakeCurseForge();
    @Getter
    private final ModSources sources;
    @Getter
    private final ServerMods mods;

    public TestSources(Path directory) throws IOException {
        sources = new ModSources(new KeyFile(directory.resolve("curseforge.key")));
        sources.key().save(FakeCurseForge.KEY);
        sources.enable(List.of(ModSource.values()));
        mods = new ServerMods(new ModCatalog(
                sources,
                Map.of(
                        ModSource.MODRINTH,
                        modrinth.source(Duration.ofSeconds(30)),
                        ModSource.CURSEFORGE,
                        curseForge.source(sources)
                )
        ));
        modrinth.version("a1", "A");
        curseForge.file(101, 10).with("downloadUrl", null);
    }

    /**
     * Returns the launcher of a server that has the mod of CurseForge.
     */
    public static Path server(Path directory) throws IOException {
        Files.createDirectories(directory.resolve("mods"));
        Files.writeString(directory.resolve("mods/installed.jar"), "content of 101");
        return ModTargetTest.launcher(directory, "1.21.1");
    }

    public void failCurseForge() {
        curseForge.status = 500;
    }

    public void use(ModSource... chosen) {
        sources.enable(Set.of(chosen));
    }

    @Override
    public void close() {
        modrinth.close();
        curseForge.close();
    }
}
