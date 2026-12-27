package io.github.justedlev.spawnkeeper.server;

public enum ServerState {

    STOPPED, STARTING, RUNNING, STOPPING, CRASHED;

    /**
     * Whether a server process exists in this state, or is being created.
     */
    public boolean isActive() {
        return this == STARTING || this == RUNNING || this == STOPPING;
    }

    /**
     * All changes that {@link ServerProcess} makes.
     */
    boolean canBecome(ServerState next) {
        return switch (next) {
            case STARTING -> !isActive();
            case RUNNING -> this == STARTING;
            // A server that is already stopping can still be forced to.
            case STOPPING -> isActive();
            // Every active server can end, also a launch before its process exists.
            case STOPPED, CRASHED -> isActive();
        };
    }

    /**
     * The state after the process has ended. An error while stopping is not a crash, and neither is the exit code 0
     * of a server that ended itself.
     */
    ServerState afterExit(int code) {
        return this != STOPPING && code != 0 ? CRASHED : STOPPED;
    }
}
