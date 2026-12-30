package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Describes servers that were not in the list before, with the settings that are already in their files.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class NewProfile {

    /**
     * Describes the server that the given file starts. Forge and NeoForge servers keep their memory limits.
     *
     * @param serverFile the server's {@code .jar} file, or the run script of Forge and NeoForge
     */
    public static ServerProfile create(String name, Path serverFile) {
        ServerProfile profile = ServerProfile.create(name, serverFile);
        return ForgeFiles.isRunScript(profile.jarName())
                ? withMemory(profile, forgeMemory(profile.directoryPath()))
                : profile;
    }

    private static ServerProfile withMemory(ServerProfile profile, ForgeFiles.Memory memory) {
        // A limit that is set wins over the default value of the other one.
        int max = memory.max() != null ? Math.max(ServerProfile.LOWEST_RAM_MB, memory.max())
                : Math.max(profile.maxRamMb(), memory.min() == null ? 0 : memory.min());
        int min = Math.min(
                max,
                Math.max(ServerProfile.LOWEST_RAM_MB, memory.min() == null ? profile.minRamMb() : memory.min())
        );
        return profile.withMinRamMb(min).withMaxRamMb(max);
    }

    private static ForgeFiles.Memory forgeMemory(Path directory) {
        // The limits are only a suggestion, and the user sees them in the settings.
        return Try.of(() -> ForgeFiles.memory(directory))
                .recover(IOException.class, e -> new ForgeFiles.Memory(null, null))
                .get();
    }
}
