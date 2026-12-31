package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.files.NewFolder;
import io.github.justedlev.spawnhelm.files.ServerArchive;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Exports a server to a file, and imports it on this or another computer. Neither ever starts a server.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServerTransfer {

    /**
     * Exports a stopped server. Meanwhile it is busy, so its files belong together.
     */
    public static Path exportTo(
            Server server,
            ServerArchive.Parts parts,
            Path target,
            TransferProgress progress
    ) throws Exception {
        return server.whileStopped(() -> {
            ServerArchive.write(server.profile(), server.automaticBackups().schedule(), parts, target, progress);
            try (var _ = LogScope.of(server.profile())) {
                LOG.info("exported to a file");
            }
            return target;
        });
    }

    /**
     * Imports a server into a new folder and adds it to the list. If any step fails, neither is there afterwards.
     *
     * @param directory  the new folder, which must be empty or missing
     * @param ramLimitMb the most memory that the server may get on this computer
     */
    public static Server importFrom(
            ServerArchive archive,
            ServerManager manager,
            String name,
            Path directory,
            int ramLimitMb,
            TransferProgress progress
    ) throws IOException, InterruptedException, UserException {
        return NewFolder.fill(
                directory,
                () -> {
                    archive.unpack(directory, progress);
                    if (Eula.isAccepted(directory)) {
                        // Whoever exported the server has agreed, which does not count for anybody else.
                        Eula.setAccepted(directory, false);
                    }
                    ServerPorts.adapt(directory, manager.servers());
                    ServerArchive.Settings settings = archive.settings().withMemoryUpTo(ramLimitMb);
                    // Backups that were due before the import have not been missed.
                    Server server = manager.add(
                            settings.profile(name, directory),
                            settings.backups().withSince(Instant.now())
                    );
                    try (var _ = LogScope.of(server.profile())) {
                        LOG.info("imported from a file");
                    }
                    return server;
                }
        );
    }
}
