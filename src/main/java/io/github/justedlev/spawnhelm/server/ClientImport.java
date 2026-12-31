package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.files.NewFolder;
import io.github.justedlev.spawnhelm.files.NewProfile;
import io.github.justedlev.spawnhelm.files.PropertiesFile;
import io.github.justedlev.spawnhelm.files.ServerLayout;
import io.github.justedlev.spawnhelm.files.StorageUse;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import io.github.justedlev.spawnhelm.files.WorldFiles;
import io.github.justedlev.spawnhelm.mods.local.ClientFolder;
import io.github.justedlev.spawnhelm.mods.local.ModFile;
import io.github.justedlev.spawnhelm.worlds.ClientWorld;
import io.github.justedlev.spawnhelm.worlds.WorldLock;
import io.github.justedlev.spawnhelm.worlds.WorldVersion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Creates a server that fits a Minecraft client, with the mods it needs and a copy of a single-player world. Never
 * changes the client, and never starts the server.
 *
 * @param client  the game folder, or the one of a launcher instance around it
 * @param source  provides the server
 * @param version one that can open the world; see {@link WorldVersion#fitting}
 * @param build   the mod loader, or null for a server without one
 * @param mods    the mods to copy, which can be empty
 * @param world   null for a server with a new world
 */
@Slf4j
public record ClientImport(
        Path client,
        ServerSource source,
        ServerSource.Version version,
        ServerSource.Build build,
        List<ModFile> mods,
        ClientWorld world
) {

    /**
     * The name of the world's folder on the server. The one of the client can have characters that cause problems.
     */
    private static final String WORLD = "world";
    /**
     * Every client has this file in its folder.
     */
    private static final String GAME_OPTIONS = "options.txt";

    /**
     * Follows the steps. {@link #accept} cancels all of them except the download and the installation, which only end
     * when the thread is interrupted.
     */
    public interface Steps extends TransferProgress {

        /**
         * The download has begun. From now on, the thread can be interrupted.
         */
        void downloading();

        /**
         * An installer runs, which does not report how far it is.
         */
        void installing();

        /**
         * The server is complete, and files of the client are about to be copied. The thread must not be interrupted
         * anymore.
         */
        void copying();
    }

    /**
     * @param javaVersion major Java version the server needs, or 0 if unknown
     */
    public record Result(Server server, int javaVersion) {
    }

    /**
     * Creates the server in a new folder and adds it to the list. If any step fails, neither is there afterwards.
     *
     * @param directory the new folder, which must be empty or missing
     */
    public Result create(ServerManager manager, String name, Path directory, Steps steps)
            throws IOException, InterruptedException, UserException {
        checkOutsideClient(directory);
        // Checked before the download too, which can take minutes.
        checkSpace(directory, inspectWorld(directory, steps));
        return NewFolder.fill(
                directory,
                () -> {
                    steps.downloading();
                    ServerSource.Download download =
                            source.download(version, build, directory, new DownloadProgress(steps));
                    steps.copying();
                    steps.accept(0);
                    copyWorld(directory, steps);
                    if (!mods.isEmpty()) {
                        ModCopy.copyToNew(directory, mods);
                    }
                    steps.accept(1);
                    ServerPorts.adapt(directory, manager.servers());
                    Server server = manager.add(NewProfile.create(name, download.jar()));
                    try (var _ = LogScope.of(server.profile())) {
                        LOG.info(
                                "created from a client, Minecraft {}, build: {}, mods: {}, world: {}",
                                version.id(),
                                build == null ? "-" : build.id(),
                                mods.size(),
                                world != null
                        );
                    }
                    return new Result(server, download.javaVersion());
                }
        );
    }

    private void copyWorld(Path directory, Steps steps) throws IOException, UserException {
        WorldFiles files = inspectWorld(directory, steps);
        checkSpace(directory, files);
        if (files == null) {
            return;
        }
        files.copyTo(directory.resolve(WORLD), steps);
        // Minecraft before 1.16 does not lock the world, and any version could have opened it meanwhile.
        if (!files.equals(inspectWorld(directory, steps))) {
            throw new UserException("error.world.changed");
        }
        PropertiesFile.update(ServerLayout.properties(directory), properties());
    }

    /**
     * Returns null if no world is copied.
     */
    private WorldFiles inspectWorld(Path directory, Steps steps) throws IOException, UserException {
        if (world == null) {
            return null;
        }
        if (WorldLock.isOpen(world.folder())) {
            throw new UserException("error.world.open", world.name());
        }
        return WorldFiles.of(world.folder(), directory, steps);
    }

    /**
     * @param files the world, or null if none is copied
     */
    private void checkSpace(Path directory, WorldFiles files) throws IOException, UserException {
        long size = files == null ? 0 : files.size();
        for (ModFile mod : mods) {
            if (!Files.isRegularFile(mod.file())) {
                throw new UserException("error.mods.gone", mod.fileName());
            }
            size += Files.size(mod.file());
        }
        StorageUse.checkSpace(directory, size);
    }

    /**
     * Refuses a folder in the one of the client, also if a link leads there.
     */
    private void checkOutsideClient(Path directory) throws IOException, UserException {
        Path existing = Stream.iterate(directory.toAbsolutePath().normalize(), path -> path != null, Path::getParent)
                .filter(Files::isDirectory)
                .findFirst()
                .orElseThrow(() -> new UserException("error.location.invalid"))
                .toRealPath();
        List<Path> folders = new ArrayList<>();
        ClientFolder.findWorlds(client).ifPresent(folders::add);
        if (ClientFolder.hasMods(client)) {
            folders.add(ClientFolder.expectedMods(client));
        }
        // The folder around copied worlds or mods can be anything, for example the home folder.
        List.copyOf(folders).stream()
                .map(folder -> folder.toAbsolutePath().normalize().getParent())
                .filter(game -> Files.exists(game.resolve(GAME_OPTIONS)))
                .forEach(folders::add);
        Optional.ofNullable(world).map(ClientWorld::folder).ifPresent(folders::add);
        for (Path folder : folders) {
            if (Files.isDirectory(folder) && existing.startsWith(folder.toRealPath())) {
                throw new UserException("error.client.location");
            }
        }
    }

    /**
     * The server takes the difficulty and the game mode from this file and not from the world, but hardcore only from
     * the world. The seed only matters if the user deletes the world later.
     */
    private Map<String, String> properties() {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("level-name", WORLD);
        properties.put("hardcore", String.valueOf(world.hardcore()));
        if (world.seed() != null) {
            properties.put("level-seed", String.valueOf(world.seed()));
        }
        if (world.gameMode() != null) {
            properties.put("gamemode", value(world.gameMode()));
        }
        if (world.hardcore()) {
            properties.put("difficulty", value(ClientWorld.Difficulty.HARD));
        } else if (world.difficulty() != null) {
            properties.put("difficulty", value(world.difficulty()));
        }
        return properties;
    }

    private String value(Enum<?> item) {
        return WorldVersion.understandsNames(version.id())
                ? item.name().toLowerCase(Locale.ROOT) : String.valueOf(item.ordinal());
    }

    @RequiredArgsConstructor
    private static final class DownloadProgress implements ServerSource.Progress {

        private final Steps steps;

        @Override
        public void accept(double share) {
            try {
                steps.accept(share);
            } catch (IOException e) {
                // Canceled. This ends the download.
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void installing() {
            steps.installing();
        }
    }
}
