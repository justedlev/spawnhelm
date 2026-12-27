package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Chooses the folder of a new server from what the user typed.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ServerFolder {

    /**
     * Returns a folder with the name of the server, which is empty or does not exist.
     */
    static Path choose(ServerManager manager, String serverName, String location) throws UserException, IOException {
        if (serverName.isEmpty()) {
            throw new UserException("error.name.empty");
        }
        String folder = fileName(serverName);
        if (folder.isEmpty()) {
            throw new UserException("error.name.invalid");
        }
        Path parent;
        try {
            parent = Path.of(location.trim());
        } catch (InvalidPathException e) {
            throw new UserException("error.location.invalid");
        }
        if (!parent.isAbsolute()) {
            throw new UserException("error.location.invalid");
        }
        Path directory = parent.resolve(folder);
        manager.checkNotReserved(directory);
        if (Files.isDirectory(directory)) {
            try (Stream<Path> files = Files.list(directory)) {
                if (files.findAny().isPresent()) {
                    throw new UserException("error.folder.exists", directory);
                }
            }
        }
        return directory;
    }

    /**
     * Leaves out what a file name cannot contain on every system. The result can be empty.
     */
    static String fileName(String serverName) {
        return serverName.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
    }
}
