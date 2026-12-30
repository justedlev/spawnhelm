package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Backups;
import io.github.justedlev.spawnhelm.files.Backups.Backup;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Everything that a user can do with the backups of a server, without a window. {@link WorldBackup} still reserves the
 * server and coordinates saving.
 *
 * <p>Methods that work with files block, and most can take long, so they do not belong on the interface thread. Only
 * {@link #snapshot}, {@link #agreeToRestore}, and {@link #changeSchedule} are quick enough for it.
 */
@RequiredArgsConstructor
public final class ServerBackups {

    private final ServerManager manager;
    private final Clock clock;

    /**
     * What is known about the backups of one server without reading files.
     *
     * @param result  how the last automatic backup went, or null if this is not known. The same object until the next
     *                one, so a new result can be recognized.
     * @param working whether an automatic backup is being made
     * @param next    when the next automatic backup is planned, or null; see {@link AutomaticBackups#next(Clock)}
     * @param state   the state of the server
     * @param busy    whether the files of the server are being backed up, restored, or deleted
     */
    public record Snapshot(
            BackupSchedule schedule,
            AutomaticBackups.Result result,
            boolean working,
            Instant next,
            ServerState state,
            boolean busy
    ) {
    }

    /**
     * A restore to which the user has agreed. It replaces the world only as it was then: if the server was started or
     * got another folder since, for example while the restore was waiting, it is refused. A server that still runs
     * refuses it by itself.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Restore {

        private final Server server;
        private final Path backup;
        /**
         * Null if the server was not started before.
         */
        private final Instant lastStart;
        private final Path directory;

        /**
         * Replaces the world, and keeps the current one in the folder with the backups. This blocks.
         */
        public void keepCurrent() throws IOException, UserException {
            unchangedDirectory();
            WorldBackup.restore(server, backup, this::unchangedDirectory);
        }

        /**
         * Replaces the world, and then permanently deletes the current one. This blocks.
         *
         * @return what could not be deleted of the replaced world. The backup is restored in any case.
         */
        public List<Path> deleteCurrent() throws IOException, UserException {
            unchangedDirectory();
            return WorldBackup.restoreAndDeleteCurrent(server, backup, this::unchangedDirectory);
        }

        private Path unchangedDirectory() throws UserException {
            if (!Objects.equals(server.process().lastStart().orElse(null), lastStart)
                    || !server.profile().directoryPath().equals(directory)) {
                throw new UserException("error.backup.changed");
            }
            return directory;
        }
    }

    public Snapshot snapshot(Server server) {
        AutomaticBackups automatic = server.automaticBackups();
        return new Snapshot(
                automatic.schedule(),
                automatic.result(),
                automatic.working(),
                automatic.next(clock).orElse(null),
                server.process().state(),
                server.isBusy()
        );
    }

    /**
     * Returns the existing backups, newest first. This can be slow, because it measures whole folders.
     */
    public List<Backup> list(Server server) throws IOException {
        return Backups.list(server.profile().directoryPath());
    }

    /**
     * Returns when the newest backup that can be restored was made, or empty if there is none. Unlike {@link #list},
     * this measures nothing.
     */
    public Optional<Instant> last(Server server) throws IOException {
        return Backups.last(server.profile().directoryPath());
    }

    /**
     * Whether automatic backups work with the type of the server.
     */
    public boolean allowsAutomatic(Server server) {
        return server.allowsBackupWhileRunning();
    }

    /**
     * Returns the name of the world that a restore replaces.
     */
    public String currentWorld(Server server) throws IOException, UserException {
        return Backups.currentWorld(server.profile().directoryPath());
    }

    /**
     * Backs up the world of a running or stopped server.
     *
     * @return the new backup
     */
    public Path create(Server server) throws IOException, UserException, InterruptedException {
        return WorldBackup.create(server);
    }

    /**
     * Remembers the server as it is now. Call it as soon as the user has agreed, and not when the work begins.
     */
    public Restore agreeToRestore(Server server, Backup backup) {
        return new Restore(
                server,
                backup.file(),
                server.process().lastStart().orElse(null),
                server.profile().directoryPath()
        );
    }

    /**
     * Deletes a backup permanently.
     */
    public void delete(Server server, Backup backup) throws IOException, UserException {
        WorldBackup.delete(server, backup.file());
    }

    /**
     * Changes and saves when automatic backups are made. If this cannot be saved, the old schedule stays.
     */
    public void changeSchedule(Server server, BackupSchedule schedule) throws IOException {
        manager.updateBackups(server, schedule);
    }
}
