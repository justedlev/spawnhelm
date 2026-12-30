package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Eula;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * A start that may need answers from the user. Both {@link #prepare} and {@link #launch} read files of the server and
 * can block, so the interface calls them in the background and asks its questions in between.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServerStart {

    private final Server server;
    /**
     * Null if no running server uses the same port.
     */
    private final ServerPorts.Conflict conflict;
    private final boolean eulaAccepted;

    /**
     * Checks what the user has to decide.
     *
     * @param all all servers in the list
     */
    public static ServerStart prepare(Server server, List<Server> all) throws UserException, IOException {
        server.checkFolder();
        return new ServerStart(
                server,
                ServerPorts.findConflict(server, all).orElse(null),
                Eula.isAccepted(server.profile().directoryPath())
        );
    }

    public Optional<ServerPorts.Conflict> conflict() {
        return Optional.ofNullable(conflict);
    }

    /**
     * Whether the user has to accept the EULA before {@link #launch}.
     */
    public boolean needsEula() {
        return !eulaAccepted;
    }

    /**
     * Saves that the user has just accepted the EULA, if this was needed, and launches the server.
     */
    public void launch() throws Exception {
        if (needsEula()) {
            server.whileStopped(() -> {
                Eula.setAccepted(server.profile().directoryPath(), true);
                return null;
            });
        }
        server.start();
    }
}
