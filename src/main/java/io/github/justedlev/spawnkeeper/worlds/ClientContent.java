package io.github.justedlev.spawnkeeper.worlds;

import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.mods.local.ClientFolder;
import io.github.justedlev.spawnkeeper.mods.local.ClientScan;
import io.github.justedlev.spawnkeeper.mods.local.GameSetup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * What a new server can take over from a Minecraft client.
 *
 * @param folder  the game folder, or the one of a launcher instance around it
 * @param setup   the version and the mod loader of the client, as far as they are known
 * @param hasMods whether the client has a folder for mods, which can be empty
 * @param worlds  the single-player worlds. The one that was played last comes first.
 * @param damaged names of the folders of worlds whose {@code level.dat} cannot be read
 */
public record ClientContent(
        Path folder,
        GameSetup setup,
        boolean hasMods,
        List<ClientWorld> worlds,
        List<String> damaged
) {

    /**
     * Reads a client folder. This can take a while if the client has many mods.
     */
    public static ClientContent of(Path chosenFolder) throws UserException, IOException, InterruptedException {
        Path folder = ClientFolder.gameOf(chosenFolder);
        boolean hasMods = ClientFolder.hasMods(folder);
        Optional<Path> directory = ClientFolder.findWorlds(folder);
        if (!hasMods && directory.isEmpty()) {
            throw new UserException("error.client.folder", chosenFolder);
        }
        // The mods can tell the loader if nothing else does.
        GameSetup setup = hasMods ? ClientScan.of(folder, GameSetup.UNKNOWN).client()
                : directory.map(ClientFolder::setup).orElse(GameSetup.UNKNOWN);
        List<ClientWorld> worlds = new ArrayList<>();
        List<String> damaged = new ArrayList<>();
        if (directory.isPresent()) {
            for (Path world : folders(directory.get())) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                try {
                    worlds.add(ClientWorld.read(world));
                } catch (IOException e) {
                    damaged.add(world.getFileName().toString());
                }
            }
        }
        worlds.sort(Comparator.comparing(ClientWorld::lastPlayed, Comparator.nullsLast(Comparator.reverseOrder())));
        return new ClientContent(folder, setup, hasMods, List.copyOf(worlds), List.copyOf(damaged));
    }

    private static List<Path> folders(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            // Follows links, as the game does if the user allows it.
            return files.filter(folder -> Files.isRegularFile(folder.resolve(ClientWorld.LEVEL))).sorted().toList();
        }
    }
}
