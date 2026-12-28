package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;
import lombok.AccessLevel;
import lombok.Getter;

import java.io.IOException;
import java.util.concurrent.Callable;

/**
 * A managed server: its saved profile and its process.
 */
@Getter
public final class Server {

    private final Configuration configuration;
    private final ServerProcess process;
    private volatile ServerProfile profile;
    private final AutomaticBackups automaticBackups = new AutomaticBackups();
    private final UsageHistory usage = new UsageHistory();

    @Getter(AccessLevel.NONE)
    private final FolderCheck folderCheck;

    /**
     * Compares the folder of a server with those of the others in the list.
     */
    @FunctionalInterface
    interface FolderCheck {
        void check(Server server) throws UserException;
    }

    /**
     * Creates a server that is not in a list, so no other one can have its folder.
     */
    Server(ServerProfile profile, Configuration configuration) {
        this(profile, configuration, server -> {
        });
    }

    Server(ServerProfile profile, Configuration configuration, FolderCheck folderCheck) {
        this.folderCheck = folderCheck;
        this.profile = profile;
        this.configuration = configuration;
        process = new ServerProcess(configuration);
    }

    void setProfile(ServerProfile profile) {
        this.profile = profile;
    }

    /**
     * Fails if another server in the list has the same folder, because both would change the same world. This reads the
     * folders of all servers, so it does not belong on the interface thread.
     */
    public void checkFolder() throws UserException {
        folderCheck.check(this);
    }

    /**
     * Reserves the files of the server for work. See {@link ServerProcess#reserve}.
     */
    void reserve(boolean onlyStopped) throws UserException {
        checkFolder();
        process.reserve(onlyStopped);
    }

    /**
     * Checks the folder and starts the server. Like {@link #checkFolder}, it does not belong on the interface thread.
     */
    public void start() throws UserException, IOException {
        checkFolder();
        startChecked();
    }

    /**
     * Starts the server without comparing folders. Only for the interface, which calls {@link #checkFolder} in the
     * background first and then asks the user on its own thread.
     */
    public void startChecked() throws UserException, IOException {
        process.start(profile);
    }

    /**
     * Whether the server's files are being backed up, restored, or deleted.
     */
    public boolean isBusy() {
        return process.isReserved();
    }

    /**
     * Whether the server can be backed up while it runs, which automatic backups need. This can read files, so it does
     * not belong on the interface thread.
     */
    public boolean allowsBackupWhileRunning() {
        return process.state().isActive()
                ? process.savesOnRequest() : ServerSoftware.detect(profile).savesOnRequest();
    }

    /**
     * Changes files of the stopped server. Meanwhile it is busy: it cannot be started, removed, or backed up.
     */
    public <T> T whileStopped(Callable<T> work) throws Exception {
        checkFolder();
        synchronized (process) {
            if (process.state().isActive()) {
                throw new UserException("error.server.running");
            }
            process.reserve(true);
        }
        try {
            return work.call();
        } finally {
            process.release();
        }
    }

    public void restart() {
        process.restart(profile);
    }
}
