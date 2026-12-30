package io.github.justedlev.spawnhelm.server;

import lombok.Getter;

import java.util.List;
import java.util.TreeSet;
import java.util.function.LongPredicate;

/**
 * What is known about one launch of a server, from the request until the end of its process. It decides how the state
 * follows from requests and log lines, but does nothing itself: {@link ServerProcess} launches and stops the process.
 *
 * <p>Each launch has its own instance, and an ended one never becomes active again. What an earlier process still
 * reports can therefore not change a later launch. Not thread-safe: {@link ServerProcess} uses it with its lock.
 */
final class ServerSession {

    /**
     * The state after a launch that has failed.
     */
    private final ServerState fallback;
    /**
     * Whether this is a restart after a crash.
     */
    @Getter
    private final boolean automatic;
    private final TreeSet<String> players = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    @Getter
    private ServerState state;
    /**
     * Whether another launch has to follow. Remains after the end, because the restart may have to wait.
     */
    @Getter
    private boolean restartRequested;
    /**
     * Describes the previous launch as long as this one has no process.
     */
    @Getter
    private boolean needsNewerJava;
    /**
     * The number of the command whose confirmation is awaited, or null.
     */
    private Long saveCommand;
    @Getter
    private boolean saved;

    private ServerSession(ServerState state, ServerState fallback, boolean automatic, boolean needsNewerJava) {
        this.state = state;
        this.fallback = fallback;
        this.automatic = automatic;
        this.needsNewerJava = needsNewerJava;
    }

    /**
     * The state of a server that was not launched yet.
     */
    static ServerSession none() {
        return new ServerSession(ServerState.STOPPED, ServerState.STOPPED, false, false);
    }

    /**
     * The launch that the user has requested after this one has ended.
     */
    ServerSession next() {
        return new ServerSession(ServerState.STARTING, state, false, needsNewerJava);
    }

    /**
     * The restart after this launch has ended. Only a running server can be restarted by the user, and that is not a
     * crash.
     */
    ServerSession nextRestart() {
        boolean crashed = state == ServerState.CRASHED;
        return new ServerSession(ServerState.STARTING, ServerState.CRASHED, crashed, needsNewerJava);
    }

    boolean isActive() {
        return state.isActive();
    }

    List<String> players() {
        return List.copyOf(players);
    }

    void processCreated() {
        needsNewerJava = false;
    }

    /**
     * Also gives up a restart that is waiting.
     *
     * @return whether the server has to be told to stop now
     */
    boolean stop() {
        restartRequested = false;
        return beginStopping();
    }

    /**
     * Requests another launch after this one, which must be active.
     *
     * @return whether the server has to be told to stop now
     */
    boolean restart() {
        restartRequested = true;
        return beginStopping();
    }

    private boolean beginStopping() {
        if (state != ServerState.STARTING && state != ServerState.RUNNING) {
            return false;
        }
        state = ServerState.STOPPING;
        return true;
    }

    /**
     * Requests another launch after a crash.
     */
    void restartAfterCrash() {
        restartRequested = true;
    }

    void cancelRestart() {
        restartRequested = false;
    }

    /**
     * Begins to wait for the confirmation of a command that saves the world.
     */
    void beginSaving(long command) {
        saved = false;
        saveCommand = command;
    }

    void endSaving() {
        saveCommand = null;
    }

    /**
     * Changes the state after a line of the log.
     *
     * @param hasBegun whether the command with this number has left the queue
     */
    void handle(String line, LongPredicate hasBegun) {
        if (!isActive()) {
            return;
        }
        if (state == ServerState.STARTING && LogEvents.isReady(line)) {
            state = ServerState.RUNNING;
        }
        if (LogEvents.needsNewerJava(line)) {
            needsNewerJava = true;
        }
        // The server can also confirm something else while the command still waits.
        if (saveCommand != null && hasBegun.test(saveCommand) && LogEvents.isSaved(line)) {
            saved = true;
        }
        LogEvents.playerChange(line).ifPresent(change -> {
            if (change.joined()) {
                players.add(change.name());
            } else {
                players.remove(change.name());
            }
        });
    }

    /**
     * Ends a launch that has failed. The server is as before.
     */
    void failed() {
        end(fallback);
        restartRequested = false;
    }

    /**
     * Ends a launch that was given up before it had a process. A requested restart still follows.
     */
    void canceled() {
        end(ServerState.STOPPED);
    }

    /**
     * Ends the launch together with its process. An end that nobody has requested is a crash, unless the server
     * reports success.
     */
    void exited(int code) {
        end(state != ServerState.STOPPING && code != 0 ? ServerState.CRASHED : ServerState.STOPPED);
    }

    private void end(ServerState newState) {
        state = newState;
        players.clear();
    }

    /**
     * Whether the server has crashed and could run if it was launched again. With the same Java, a server that needs a
     * newer one would only fail again.
     */
    boolean canRestartAfterCrash() {
        return state == ServerState.CRASHED && !needsNewerJava;
    }
}
