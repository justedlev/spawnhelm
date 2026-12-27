package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerFolderTest {

    @TempDir
    Path home;

    /**
     * New servers are created next to the files of Spawnkeeper. This must be found before anything is downloaded.
     */
    @Test
    void refusesFolderForLogFiles() throws Exception {
        AppStorage storage = AppStorage.inHome(home);
        ServerManager manager = new ServerManager(storage, Configuration.defaults().servers());
        String location = storage.serversDirectory().toString();
        for (String name : new String[]{"logs", "Logs", "logs!"}) {
            assertEquals(
                    "error.folder.reserved",
                    assertThrows(UserException.class, () -> ServerFolder.choose(manager, name, location)).key()
            );
        }
        assertEquals(
                storage.serversDirectory().resolve("My logs"), ServerFolder.choose(manager, "My logs", location)
        );
        assertEquals(home.resolve("logs"), ServerFolder.choose(manager, "logs", home.toString()));
        assertFalse(Files.exists(storage.serversDirectory()));
    }
}
