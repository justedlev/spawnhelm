package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.server.ServerManager;
import lombok.RequiredArgsConstructor;

/**
 * Ends the application after the servers have stopped and backup work is finished, if the user agrees to that.
 */
@RequiredArgsConstructor
final class ExitSteps {

    private final ServerManager manager;
    private final Background background;
    private final Dialogs dialogs;
    private final Texts texts;
    private final Runnable end;
    private boolean accepted;
    /**
     * Installs a new version instead of only ending the application, or null.
     */
    private Runnable update;
    private boolean updating;

    /**
     * Whether the user has agreed, so that the application ends as soon as possible.
     */
    boolean isAccepted() {
        return accepted;
    }

    /**
     * Ends the application if nothing has to be finished, and asks otherwise. If the user has already agreed, offers to
     * stop waiting instead.
     *
     * @return whether the user has just agreed, so that {@link #proceed} has to be called regularly from now on
     */
    boolean request() {
        boolean active = manager.hasActiveServers();
        if (updating) {
            // The application ends in a moment. Before that, the new version could not be installed.
            return false;
        }
        if (!manager.hasUnfinishedWork()) {
            end.run();
        } else if (!accepted) {
            String question = texts.get(active ? "exit.confirm" : "exit.backup.confirm");
            if (dialogs.confirm(
                    background.hasWaiting() ? question + "\n\n" + texts.get("exit.work-waiting") : question,
                    texts.get(active ? "exit.stop" : "exit.backup.finish")
            )) {
                accept();
                return true;
            }
        } else if (!active) {
            dialogs.info(texts.get("exit.backup.waiting"));
        } else if (dialogs.confirm(
                texts.get("exit.waiting"), texts.get("exit.force"),
                texts.get("exit.keep-waiting")
        )) {
            manager.killAll();
        }
        return false;
    }

    /**
     * Installs a new version after everything has finished. The user has already agreed to that and to stopping the
     * servers. {@link #proceed} has to be called regularly from now on.
     */
    void acceptUpdate(Runnable update) {
        this.update = update;
        accept();
    }

    private void accept() {
        accepted = true;
        manager.beginClosing();
        // It would be refused when its turn comes, and the user already knows that it does not begin.
        background.cancelWaiting();
    }

    /**
     * Ends the application at once, after a new version has been installed or its installation has begun.
     */
    void finish() {
        end.run();
    }

    /**
     * Continues normally, because the new version could not be installed.
     */
    void cancel() {
        update = null;
        updating = false;
        accepted = false;
        manager.cancelClosing();
    }

    /**
     * Stops the servers that are not being backed up. Returns true once everything is finished and the end begins.
     */
    boolean proceed() {
        if (updating) {
            return true;
        }
        if (manager.hasUnfinishedWork()) {
            manager.stopIdle();
        } else if (update != null) {
            // An open dialog can be creating or importing a server, which the update must not interrupt.
            if (!dialogs.isAnyOpen()) {
                updating = true;
                update.run();
                return true;
            }
        } else if (!dialogs.isShowingError()) {
            end.run();
            return true;
        }
        return false;
    }
}
