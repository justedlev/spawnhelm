package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.files.ForgeFiles;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Creates the first profile of a server from its files.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProfileFactory {

    /**
     * Describes a server that was not in the list before. Forge and NeoForge servers keep their memory limits.
     */
    public static ServerProfile create(String name, Path jar) {
        Path absolute = jar.toAbsolutePath().normalize();
        int min = 1024;
        int max = 2048;
        if (ForgeFiles.isRunScript(absolute.getFileName().toString())) {
            ForgeFiles.Memory memory = forgeMemory(absolute.getParent());
            // A limit that is set wins over the default value of the other one.
            max = memory.max() != null ? Math.max(ServerProfile.LOWEST_RAM_MB, memory.max())
                    : Math.max(max, memory.min() == null ? 0 : memory.min());
            min = Math.min(max, Math.max(ServerProfile.LOWEST_RAM_MB, memory.min() == null ? min : memory.min()));
        }
        return new ServerProfile(
                UUID.randomUUID().toString(), name, absolute.getParent().toString(),
                absolute.getFileName().toString(), min, max, "", "", "", false, false, false
        );
    }

    private static ForgeFiles.Memory forgeMemory(Path directory) {
        // The limits are only a suggestion, and the user sees them in the settings.
        return Try.of(() -> ForgeFiles.memory(directory))
                .recover(IOException.class, e -> new ForgeFiles.Memory(null, null))
                .get();
    }
}
