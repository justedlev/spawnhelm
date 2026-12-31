package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.ServerPorts;
import io.github.justedlev.spawnhelm.server.ServerStart;
import lombok.RequiredArgsConstructor;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Prepares the start or restart of a server: waits for unsaved changes, reads files in the background, and asks the
 * user what is not clear. Another click does nothing meanwhile.
 *
 * <p>All methods belong to the interface thread. Each window has its own steps. If another window replaces it, the
 * steps that have begun go on, with their questions and errors.
 */
@RequiredArgsConstructor
final class StartSteps {

    private final ServerManager manager;
    private final Background background;
    private final Texts texts;
    private final UnsavedChanges unsavedChanges;
    /**
     * Asks a question with the name of the action, and returns whether the user agrees.
     */
    private final BiPredicate<String, String> confirm;
    private final BooleanSupplier acceptEula;
    private final BiConsumer<Server, Throwable> showError;
    /**
     * Shows a changed state in the window.
     */
    private final Runnable refresh;
    /**
     * Receives a server that was launched. The user may look at another one by now.
     */
    private final Consumer<Server> onStarted;
    /**
     * Servers that the user has started, until they are launched or the start has failed.
     */
    private final Set<Server> starting = new HashSet<>();
    /**
     * Servers whose port is being compared before they restart. Separate, because a server that is still being launched
     * can already be restarted.
     */
    private final Set<Server> restarting = new HashSet<>();

    boolean isStarting(Server server) {
        return starting.contains(server);
    }

    void start(Server server) {
        if (!starting.add(server)) {
            return;
        }
        refresh.run();
        // The server must not start with the settings from before.
        unsavedChanges.afterSaving(() -> prepareStart(server), () -> finishStart(server, null));
    }

    private void prepareStart(Server server) {
        background.run(
                () -> ServerStart.prepare(server, manager.servers()),
                start -> confirmStart(server, start),
                error -> finishStart(server, error)
        );
    }

    /**
     * Asks everything on this thread, and then launches in the background.
     */
    private void confirmStart(Server server, ServerStart start) {
        // The user can exit or remove the server while its files are read.
        if (manager.closing() || !manager.servers().contains(server)
                || !confirmPort(server, start.conflict(), "port.start")
                || start.needsEula() && !acceptEula.getAsBoolean()) {
            finishStart(server, null);
            return;
        }
        background.run(
                () -> {
                    start.launch();
                    return null;
                },
                done -> {
                    onStarted.accept(server);
                    finishStart(server, null);
                },
                error -> finishStart(server, error)
        );
    }

    /**
     * @param error the failure, or null after a success or if the user has decided against the start
     */
    private void finishStart(Server server, Throwable error) {
        starting.remove(server);
        refresh.run();
        // The user has agreed to exit, so this refusal is no news, and its message would only delay the exit.
        boolean closing = error instanceof UserException problem && problem.key().equals("error.closing");
        if (error != null && !closing) {
            showError.accept(server, error);
        }
    }

    void restart(Server server) {
        if (!restarting.add(server)) {
            return;
        }
        // The server must not start with the settings from before.
        unsavedChanges.afterSaving(() -> prepareRestart(server), () -> restarting.remove(server));
    }

    private void prepareRestart(Server server) {
        // Asked before stopping, so the server keeps running if the user cancels.
        background.run(
                () -> ServerPorts.findConflict(server, manager.servers()),
                conflict -> {
                    // It can stop while the file is read or the question is open. That must not become a restart.
                    if (canStop(server) && confirmPort(server, conflict, "port.restart") && canStop(server)) {
                        server.restart();
                    }
                    restarting.remove(server);
                    refresh.run();
                },
                error -> {
                    restarting.remove(server);
                    showError.accept(server, error);
                }
        );
    }

    private static boolean canStop(Server server) {
        return server.process().state().canStop();
    }

    /**
     * Asks before a start that is likely to fail. It may still work: some programs do not use server.properties.
     */
    private boolean confirmPort(Server server, Optional<ServerPorts.Conflict> found, String action) {
        return found
                .map(conflict -> confirm.test(
                        texts.get(
                                "port.confirm",
                                conflict.server().profile().name(),
                                conflict.port(),
                                server.profile().name()
                        ),
                        texts.get(action)
                ))
                .orElse(true);
    }
}
