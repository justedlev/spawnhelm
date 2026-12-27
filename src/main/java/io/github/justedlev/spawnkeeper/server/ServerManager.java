package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.SafeThrowableConverter;
import io.github.justedlev.spawnkeeper.files.ServerFiles;
import io.github.justedlev.spawnkeeper.model.BackupSchedule;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.vavr.control.Try;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * The list of managed servers. Every change is saved immediately. All methods are thread-safe.
 */
@Slf4j
public final class ServerManager {

    /**
     * Held while folders are compared, so no other server can get the same folder meanwhile. Separate from the lock of
     * this object, because the interface saves changes with that one and must not wait for a slow drive.
     */
    private final Object folders = new Object();
    private final AppStorage storage;
    private final Configuration configuration;
    private final List<Server> servers = new CopyOnWriteArrayList<>();
    private volatile boolean closing;
    private boolean closed;

    public ServerManager(AppStorage storage, Configuration configuration) throws IOException {
        this.storage = storage;
        this.configuration = configuration;
        var schedules = storage.loadBackupSchedules();
        for (ServerProfile profile : storage.loadServers()) {
            // Folders are not compared here: a disconnected drive would delay the start. See findSharedFolders.
            Server server = new Server(profile, configuration, this::checkFolder);
            BackupSchedule schedule = schedules.get(profile.id());
            server.automaticBackups().setSchedule(schedule == null ? BackupSchedule.OFF : schedule);
            servers.add(server);
        }
    }

    public List<Server> servers() {
        return List.copyOf(servers);
    }

    public Server add(ServerProfile profile) throws UserException, IOException {
        return add(profile, BackupSchedule.OFF);
    }

    /**
     * Adds a server that already has settings for its automatic backups. This compares folders, so it does not belong on
     * the interface thread.
     */
    public Server add(ServerProfile profile, BackupSchedule schedule) throws UserException, IOException {
        profile.validate();
        synchronized (folders) {
            ServerFolder folder = findFreeFolder(profile, null);
            Server server = new Server(profile, configuration, this::checkFolder);
            server.setFolderChecked(folder.isAvailable());
            server.automaticBackups().setSchedule(schedule);
            register(server, schedule);
            return server;
        }
    }

    private synchronized void register(Server server, BackupSchedule schedule) throws IOException {
        server.process().refuseWork(closing);
        servers.add(server);
        try {
            if (!schedule.equals(BackupSchedule.OFF)) {
                // Saved first: settings without a server are ignored, but a server without its settings has no backups.
                storage.saveBackupSchedules(AutomaticBackups.schedules(servers));
            }
            save();
        } catch (IOException e) {
            servers.remove(server);
            throw e;
        }
        try (var _ = LogScope.of(server.profile())) {
            LOG.info("added to the list");
        }
    }

    /**
     * Changes the settings of a server. Folders are only compared if the folder changes, so all other changes are quick
     * and also possible for servers that share a folder.
     */
    public void update(Server server, ServerProfile profile) throws UserException, IOException {
        profile.validate();
        if (profile.directory().equals(server.profile().directory())) {
            replaceProfile(server, profile);
            return;
        }
        synchronized (folders) {
            ServerFolder folder = findFreeFolder(profile, server);
            replaceProfile(server, profile);
            server.setFolderChecked(folder.isAvailable());
        }
    }

    private synchronized void replaceProfile(Server server, ServerProfile profile) throws IOException {
        ServerProfile previous = server.profile();
        server.setProfile(profile);
        try {
            save();
        } catch (IOException e) {
            server.setProfile(previous);
            throw e;
        }
    }

    /**
     * Finds servers in the saved list that have the same folder. They stay in the list, but cannot be used until the
     * user has removed all but one. Call it once after the start, outside the interface thread.
     *
     * @return the servers of each shared folder
     */
    public List<List<Server>> findSharedFolders() {
        synchronized (folders) {
            // Each folder is read only once, because a drive that is not connected can take long to answer.
            Map<Server, ServerFolder> read = new LinkedHashMap<>();
            servers.forEach(server -> read.put(server, ServerFolder.ofSaved(server.profile().directory())));
            List<List<Server>> shared = new ArrayList<>();
            read.forEach((server, folder) -> {
                List<Server> same = read.keySet().stream()
                        .filter(other -> other == server || folder.isSameAs(read.get(other)))
                        .toList();
                server.setFolderChecked(folder.isAvailable() && same.size() == 1);
                // The others of the same folder would only repeat it.
                if (same.size() > 1 && same.getFirst() == server) {
                    shared.add(same);
                    LOG.warn("The same folder belongs to: "
                            + same.stream().map(other -> other.profile().logName()).collect(Collectors.joining(", ")));
                }
            });
            return shared;
        }
    }

    /**
     * Fails if another server has the same folder. Compares again until the folder was available once and belonged only
     * to this server, because a folder on a disconnected drive cannot be compared.
     */
    private void checkFolder(Server server) throws UserException {
        if (server.folderChecked()) {
            return;
        }
        synchronized (folders) {
            ServerFolder folder = ServerFolder.ofSaved(server.profile().directory());
            Optional<Server> other = findInFolder(folder, server);
            server.setFolderChecked(folder.isAvailable() && other.isEmpty());
            if (other.isPresent()) {
                other.get().setFolderChecked(false);
                throw new UserException("error.server.shared", server.profile().name(), other.get().profile().name());
            }
        }
    }

    /**
     * Fails if Spawnkeeper needs this folder for its own files. {@link #add} checks this too, but a new server should
     * not be downloaded before.
     */
    public void checkNotReserved(Path folder) throws UserException {
        if (storage.isReserved(folder)) {
            throw new UserException("error.folder.reserved", folder);
        }
    }

    /**
     * @param server the server that gets the folder, or null if it is new
     */
    private ServerFolder findFreeFolder(ServerProfile profile, Server server) throws UserException {
        checkNotReserved(profile.directoryPath());
        ServerFolder folder = ServerFolder.of(profile.directoryPath());
        Optional<Server> owner = findInFolder(folder, server);
        if (owner.isPresent()) {
            // Two servers in one directory would share, and corrupt, the same world.
            throw new UserException("error.server.duplicate", owner.get().profile().name());
        }
        return folder;
    }

    /**
     * @param except the server to leave out, or null
     */
    private Optional<Server> findInFolder(ServerFolder folder, Server except) {
        return servers.stream()
                .filter(server -> server != except)
                .filter(server -> folder.isSameAs(ServerFolder.ofSaved(server.profile().directory())))
                .findFirst();
    }

    /**
     * Changes the automatic backups of a server. Existing backups are not touched until the next one is made.
     */
    public synchronized void updateBackups(Server server, BackupSchedule schedule) throws IOException {
        AutomaticBackups automatic = server.automaticBackups();
        BackupSchedule previous = automatic.schedule();
        automatic.setSchedule(schedule);
        try {
            storage.saveBackupSchedules(AutomaticBackups.schedules(servers));
        } catch (IOException e) {
            automatic.setSchedule(previous);
            throw e;
        }
    }

    /**
     * Removes the server from the list. Its files are not touched.
     */
    public void remove(Server server) throws UserException, IOException {
        if (server.process().state().isActive()) {
            throw new UserException("error.server.running");
        }
        // Never released after a successful removal, so a backup that is about to begin cannot use the folder.
        server.process().reserve(true);
        try (var _ = LogScope.of(server.profile())) {
            forget(server);
            LOG.info("removed from the list, its files stay");
        } catch (IOException e) {
            server.process().release();
            throw e;
        }
    }

    /**
     * Finds out which files {@link #delete} would delete. Fails if the folder is not safe to delete.
     */
    public ServerFiles.Contents inspectFiles(Server server) throws UserException, IOException {
        ServerFiles.Contents contents =
                ServerFiles.inspect(server.profile().directoryPath(), server.profile().jarName());
        for (Path folder : storage.protectedFolders()) {
            if (contents.folder().getParent() == null || realPath(folder).startsWith(contents.folder())) {
                throw new UserException("error.delete.folder", contents.folder());
            }
        }
        Optional<Server> owner = findInFolder(ServerFolder.of(contents.folder()), server);
        if (owner.isPresent()) {
            throw new UserException("error.delete.shared", owner.get().profile().name());
        }
        for (Server other : servers) {
            if (other != server && realPath(other.profile().directoryPath()).startsWith(contents.folder())) {
                throw new UserException("error.delete.shared", other.profile().name());
            }
        }
        return contents;
    }

    /**
     * Deletes the files of the server and removes it from the list. If some files cannot be deleted, it stays there.
     *
     * @param confirmed what the user has agreed to delete
     */
    public void delete(Server server, ServerFiles.Contents confirmed) throws UserException, IOException {
        if (server.process().state().isActive()) {
            throw new UserException("error.server.running");
        }
        server.process().reserve(true);
        boolean deleted = false;
        try (var _ = LogScope.of(server.profile())) {
            if (!inspectFiles(server).equals(confirmed)) {
                throw new UserException("error.delete.changed");
            }
            ServerFiles.delete(confirmed);
            forget(server);
            deleted = true;
            LOG.info("deleted with its files");
        } catch (IOException | UserException | RuntimeException e) {
            try (var _ = LogScope.of(server.profile())) {
                LOG.warn("not deleted: {}", SafeThrowableConverter.describe(e));
            }
            throw e;
        } finally {
            // As in remove, nothing may use the server afterwards.
            if (!deleted) {
                server.process().release();
            }
        }
    }

    private synchronized void forget(Server server) throws IOException {
        // Saved first, so the window never shows a server as removed while it is still in the saved list.
        storage.saveServers(servers.stream().filter(other -> other != server).map(Server::profile).toList());
        servers.remove(server);
    }

    /**
     * The path without symbolic links, so different paths of the same folder are equal.
     */
    private static Path realPath(Path path) {
        return Try.of(path::toRealPath)
                .recover(IOException.class, e -> path.toAbsolutePath().normalize())
                .get();
    }

    public boolean hasActiveServers() {
        return servers.stream().anyMatch(server -> server.process().state().isActive());
    }

    /**
     * Whether the files of any server are being backed up, restored, or deleted.
     */
    public boolean hasBusyServers() {
        return servers.stream().anyMatch(Server::isBusy);
    }

    /**
     * Whether any server is running or being launched, or its files are being backed up, restored, or deleted.
     */
    public boolean hasUnfinishedWork() {
        // In this order, because the end of a backup can begin a restart that was waiting for it.
        return hasBusyServers() || hasActiveServers();
    }

    /**
     * Whether servers are not started, backed up, or changed anymore.
     */
    public boolean isClosing() {
        return closing;
    }

    /**
     * From now on, no server starts, also not after a crash, and no work with the files of a server begins. Work that
     * has already begun continues, and the servers keep running until they are stopped.
     */
    public synchronized void beginClosing() {
        closing = true;
        servers.forEach(server -> server.process().refuseWork(true));
    }

    /**
     * Allows everything again, because the application stays open after all. Does nothing after {@link #close}.
     */
    public synchronized void cancelClosing() {
        if (!closed) {
            closing = false;
            servers.forEach(server -> server.process().refuseWork(false));
        }
    }

    /**
     * Like {@link #beginClosing}, but it cannot be canceled.
     */
    public synchronized void close() {
        closed = true;
        beginClosing();
    }

    /**
     * Stops the servers, except those that are being backed up. Call it again to stop them afterwards.
     */
    public void stopIdle() {
        for (Server server : servers) {
            ServerState state = server.process().state();
            boolean backingUp = server.isBusy() && (state == ServerState.STARTING || state == ServerState.RUNNING);
            if (!backingUp) {
                server.process().stop();
            }
        }
    }

    public void stopAll() {
        servers.forEach(server -> server.process().stop());
    }

    public void killAll() {
        servers.forEach(server -> server.process().kill());
    }

    private void save() throws IOException {
        storage.saveServers(servers.stream().map(Server::profile).toList());
    }
}
