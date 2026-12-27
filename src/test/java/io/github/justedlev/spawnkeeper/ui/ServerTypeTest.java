package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.download.FakeService;
import io.github.justedlev.spawnkeeper.download.ServiceAddresses;
import io.github.justedlev.spawnkeeper.download.VersionCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.URI;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerTypeTest {

    /**
     * All addresses have the same type, so the compiler does not notice if two are mixed up.
     */
    @ParameterizedTest
    @CsvSource(
            {
                    "VANILLA, /mojang", "PAPER, /paper/graphql", "FOLIA, /paper/graphql",
                    "PURPUR, /purpur/v2/purpur", "FABRIC, /fabric/v2/versions/loader",
                    "QUILT, /quilt/v3/versions/game", "FORGE, /forge/net/minecraftforge/forge/maven-metadata.xml",
                    "NEOFORGE, /neoforge/net/neoforged/neoforge/maven-metadata.xml"
            }
    )
    void asksItsOwnService(ServerType type, String path) throws Exception {
        try (FakeService service = new FakeService()) {
            // There is no answer, so only the first request is sent.
            assertThrows(Exception.class, () -> type.source(context(service.uri())).versions());
            assertEquals(Set.of(path), service.requests());
        }
    }

    @Test
    void findsRecommendedBuildsOfForge() throws Exception {
        try (FakeService service = new FakeService()) {
            service.serve(
                    "/forge/net/minecraftforge/forge/maven-metadata.xml",
                    "<metadata><versioning><versions><version>1.20.1-47.4.0</version></versions></versioning></metadata>"
            );
            assertThrows(Exception.class, () -> ServerType.FORGE.source(context(service.uri())).versions());
            assertEquals(
                    Set.of("/forge/net/minecraftforge/forge/maven-metadata.xml", "/promotions"), service.requests()
            );
        }
    }

    /**
     * Every service has its own folder on the local server.
     */
    private static UiContext context(URI services) {
        Configuration defaults = Configuration.defaults();
        ServiceAddresses addresses = new ServiceAddresses(
                services.resolve("mojang"), services.resolve("paper/"), services.resolve("purpur/"),
                services.resolve("fabric/"), services.resolve("quilt/"), services.resolve("forge/"),
                services.resolve("promotions"), services.resolve("neoforge/"), services.resolve("modrinth/"),
                services.resolve("releases")
        );
        Configuration configuration = new Configuration(
                addresses, defaults.stallTimeout(), defaults.releaseCheckTimeout(), defaults.servers(),
                defaults.backupRetryDelay(), defaults.usageInterval(), defaults.folderTimeout(), defaults.logging()
        );
        return new UiContext(
                configuration, null, null, null, new VersionCatalog(addresses.mojang(), defaults.stallTimeout()),
                null, null, null, null, null, null, Map.of(), null, true, null, true, null, true, null, null, null
        );
    }
}
