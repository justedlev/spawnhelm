package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Everything that {@link ServerProcess} does with files and with the process itself. Each of these steps can block for
 * any time, so none of them may run on the interface thread or while a lock is held. Tests replace them to block or to
 * fail at a known point.
 */
class ProcessIO {

    /**
     * What the files of the server say about its launch.
     *
     * @param savesOnRequest whether the server can confirm that it has saved its world
     */
    record Launch(List<String> command, ServerAddress address, boolean savesOnRequest) {
    }

    /**
     * Reads and checks the files of the server.
     */
    Launch prepare(ServerProfile profile) throws UserException, IOException {
        profile.validate();
        if (!Files.isRegularFile(profile.jarPath())) {
            throw new UserException("error.jar.missing", profile.jarPath());
        }
        ServerAddress address = ServerAddress.of(profile.directoryPath());
        if (!Eula.isAccepted(profile.directoryPath())) {
            throw new UserException("error.eula");
        }
        return new Launch(LaunchCommand.of(profile), address, ServerSoftware.detect(profile).savesOnRequest());
    }

    Process start(ServerProfile profile, List<String> command) throws IOException {
        return new ProcessBuilder(command)
                .directory(profile.directoryPath().toFile())
                .redirectErrorStream(true)
                .start();
    }

    /**
     * Waits while the server does not read its input and the pipe to it is full.
     */
    void write(Process process, String line) throws IOException {
        OutputStream input = process.getOutputStream();
        input.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        input.flush();
    }
}
