package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerTypeTest {

    /**
     * The names that {@link ServerSoftware#detect} uses.
     */
    @ParameterizedTest
    @CsvSource({
            "Vanilla, VANILLA", "Paper, PAPER", "Folia, FOLIA", "Purpur, PURPUR", "Fabric, FABRIC", "Quilt, QUILT",
            "Forge, FORGE", "NeoForge, NEOFORGE"
    })
    void recognizesDetectedType(String name, ServerType type) {
        assertEquals(Optional.of(type), ServerType.of(new ServerSoftware(name, "1.21.8")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Another"})
    void staysUnknown(String name) {
        assertEquals(Optional.empty(), ServerType.of(new ServerSoftware(name, "1.16.5")));
    }

    @Test
    void everyTypeHasItsOwnIcon() {
        assertEquals(
                ServerType.values().length + 1,
                Stream.concat(Stream.of(ServerType.values()).map(ServerType::icon), Stream.of(ServerType.UNKNOWN_ICON))
                        .collect(Collectors.toSet())
                        .size()
        );
    }
}
