package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Backups;
import io.github.justedlev.spawnhelm.files.SafeThrowableConverter;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Creates, restores, and deletes backups in coordination with the server process.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorldBackup {

    @FunctionalInterface
    private interface Copy {
        Path create(Path serverDirectory) throws IOException, UserException;
    }

    /**
     * Returns the server's folder whose world a restore replaces, or refuses the restore. It is only asked after the
     * server was reserved. Reserving can wait for a slow drive, and what was checked before could be outdated by then.
     */
    @FunctionalInterface
    interface ReplacedFolder {
        Path find() throws UserException;
    }

    /**
     * Backs up the world. A running server is told to pause automatic saving meanwhile.
     */
    public static Path create(Server server) throws IOException, UserException, InterruptedException {
        server.reserve(false);
        try (var _ = LogScope.of(server.profile())) {
            Path backup = server.process().state().isActive()
                    ? createRunning(server, Backups::create)
                    : Backups.create(server.profile().directoryPath());
            LOG.info("created the backup {}", Backups.logName(backup));
            return backup;
        } catch (Throwable e) {
            logFailure(server, "the backup failed", e);
            throw e;
        } finally {
            server.process().release();
        }
    }

    /**
     * Backs up the world of a running server for its schedule, and then deletes the automatic backups that are too many.
     *
     * @return the result, or null if there is no backup because the server is busy or not running
     */
    static AutomaticBackups.Result createAutomatic(Server server, Clock clock)
            throws IOException, UserException, InterruptedException {
        server.checkFolder();
        ServerProcess process = server.process();
        if (!process.reserveRunning()) {
            return null;
        }
        AutomaticBackups automatic = server.automaticBackups();
        automatic.setWorking(true);
        try (var _ = LogScope.of(server.profile())) {
            Path created;
            try {
                created = createRunning(
                        server,
                        directory -> Backups.createAutomatic(directory, LocalDateTime.now(clock))
                );
            } catch (IOException | UserException e) {
                // A server that was stopped meanwhile is not a problem. It is backed up when it runs again.
                if (process.state() != ServerState.RUNNING) {
                    return null;
                }
                throw e;
            }
            LOG.info("created the automatic backup {}", Backups.logName(created));
            Throwable error = null;
            // The user may have changed the schedule meanwhile, for example to keep more backups.
            BackupSchedule schedule = automatic.schedule();
            if (schedule.enabled()) {
                try {
                    int deleted = Backups.deleteOldAutomatic(
                            server.profile().directoryPath(),
                            created,
                            schedule.keep()
                    );
                    if (deleted > 0) {
                        LOG.info("deleted old automatic backups: {}", deleted);
                    }
                } catch (IOException | UserException e) {
                    LOG.warn("old automatic backups were not deleted", e);
                    error = e;
                }
            }
            return new AutomaticBackups.Result(clock.instant(), created, error);
        } finally {
            automatic.setWorking(false);
            process.release();
        }
    }

    private static Path createRunning(Server server, Copy copy)
            throws IOException, UserException, InterruptedException {
        ServerProcess process = server.process();
        ServerState state = process.state();
        // Copying without a confirmation could save a half-written world.
        if (state != ServerState.STOPPING && !process.savesOnRequest()) {
            throw new UserException("error.backup.folia");
        }
        if (state != ServerState.RUNNING) {
            throw new UserException("error.backup.busy");
        }
        process.send("save-off");
        try {
            if (!process.save(server.settings().saveTimeout())) {
                throw new UserException("error.backup.save");
            }
            Path backup = copy.create(server.profile().directoryPath());
            // A server that stops writes to the world, so the copied files may not belong together.
            if (process.state() != ServerState.RUNNING) {
                Files.delete(backup);
                throw new UserException("error.backup.interrupted");
            }
            return backup;
        } finally {
            process.resumeSaving();
        }
    }

    /**
     * Replaces the world with a backup, and keeps the current world in the folder with the backups.
     */
    static void restore(Server server, Path backup, ReplacedFolder folder) throws IOException, UserException {
        server.reserve(true);
        try (var _ = LogScope.of(server.profile())) {
            Backups.restore(folder.find(), backup);
            LOG.info("restored the backup {}", Backups.logName(backup));
        } catch (Throwable e) {
            logFailure(server, "the backup was not restored", e);
            throw e;
        } finally {
            server.process().release();
        }
    }

    /**
     * Replaces the world with a backup, and then permanently deletes the current world.
     *
     * @return what could not be deleted of the replaced world. The backup is restored in any case.
     */
    static List<Path> restoreAndDeleteCurrent(Server server, Path backup, ReplacedFolder folder)
            throws IOException, UserException {
        server.reserve(true);
        try (var _ = LogScope.of(server.profile())) {
            List<Path> left = Backups.restoreAndDeleteCurrent(folder.find(), backup);
            LOG.info("restored the backup {} without keeping the replaced world", Backups.logName(backup));
            if (!left.isEmpty()) {
                LOG.warn("files of the replaced world that were not deleted: {}", left.size());
            }
            return left;
        } catch (Throwable e) {
            logFailure(server, "the backup was not restored", e);
            throw e;
        } finally {
            server.process().release();
        }
    }

    /**
     * Deletes a backup permanently. The server can be running, because it does not use its backups.
     */
    static void delete(Server server, Path backup) throws IOException, UserException {
        server.reserve(false);
        try (var _ = LogScope.of(server.profile())) {
            Backups.delete(server.profile().directoryPath(), backup);
            LOG.info("deleted the backup {}", Backups.logName(backup));
        } catch (Throwable e) {
            logFailure(server, "the backup was not deleted", e);
            throw e;
        } finally {
            server.process().release();
        }
    }

    /**
     * Only in one line, because the interface shows the error, which logs its stack trace. The scope of the work has
     * already ended when its errors are caught.
     */
    private static void logFailure(Server server, String message, Throwable error) {
        try (var _ = LogScope.of(server.profile())) {
            LOG.warn("{}: {}", message, SafeThrowableConverter.describe(error));
        }
    }
}
