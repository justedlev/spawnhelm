package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.mods.local.ModCopy;
import io.github.justedlev.spawnkeeper.mods.local.ModFile;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * Copies mods from a client to a server in the list, which must be stopped and stays reserved until the end.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServerModCopy {

    public static ModCopy.Result copy(Server server, List<ModFile> mods) throws Exception {
        try (var _ = LogScope.of(server.profile())) {
            ModCopy.Result result = server.whileStopped(() -> ModCopy.copy(server.profile().directoryPath(), mods));
            LOG.info(
                    "mods installed from a client: {}, skipped: {}", result.copied().size(), result.skipped().size()
            );
            return result;
        }
    }
}
