package io.github.justedlev.spawnhelm.server;

public enum ServerState {

    STOPPED, STARTING, RUNNING, STOPPING, CRASHED;

    /**
     * Whether a server process exists in this state, or is being created.
     */
    public boolean isActive() {
        return this == STARTING || this == RUNNING || this == STOPPING;
    }

    /**
     * Whether the server can be asked to stop, which a restart begins with.
     */
    public boolean canStop() {
        return this == STARTING || this == RUNNING;
    }
}
