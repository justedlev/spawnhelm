package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.download.VersionCatalog;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.mods.catalog.ModCatalog;
import io.github.justedlev.spawnhelm.mods.catalog.ModSources;
import io.github.justedlev.spawnhelm.mods.catalog.ServerMods;
import io.github.justedlev.spawnhelm.server.BackupScheduler;
import io.github.justedlev.spawnhelm.server.ServerBackups;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.UsageMonitor;
import io.github.justedlev.spawnhelm.server.Workers;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Everything of one run of the application that does not need a window: the reserved data, the servers, and the threads
 * that work with them.
 *
 * <p>The window normally stops the servers before it closes, and asks the user meanwhile. The shutdown here then finds
 * nothing to stop. It also covers all other ends, such as a signal from the operating system, when nobody can be asked.
 * It only waits for a limited time, and never forces a server to stop.
 */
@Slf4j
final class ServerRuntime implements AutoCloseable {

    private static final Duration POLL_INTERVAL = Duration.ofMillis(50);
    private static final Duration BACKUP_CHECK_INTERVAL = Duration.ofSeconds(10);

    /**
     * How long the shutdown waits. The process ends after that, whether everything has finished or not.
     *
     * @param files   for work that has reserved a server, such as a backup, from the beginning of the shutdown. Servers
     *                that are still being backed up are asked to stop then.
     * @param servers for the servers and that work, also from the beginning
     * @param writes  for other work to finish by itself after that, such as saving a console to a file
     * @param reads   for the work that is still left then, such as a download, after it was interrupted
     */
    record Limits(Duration files, Duration servers, Duration writes, Duration reads) {

        static final Limits DEFAULT = new Limits(
                Duration.ofMinutes(4),
                Duration.ofMinutes(5),
                Duration.ofSeconds(1),
                Duration.ofSeconds(5)
        );

        Duration total() {
            return servers.plus(writes).plus(reads);
        }
    }

    private final Startup startup;
    private final Limits limits;
    /**
     * Runs slow work of the window.
     */
    @Getter
    private final Workers workers = new Workers();
    @Getter
    private final VersionCatalog catalog;
    @Getter
    private final ModSources modSources;
    @Getter
    private final ServerMods mods;
    private final Clock clock;
    private final BackupScheduler scheduler;
    private final Duration backupCheckInterval;
    /**
     * Does the shutdown for all callers. They only wait for it, because a server or a drive that does not answer can
     * block it for longer than the limits.
     */
    private final Thread shutdown = Thread.ofPlatform().daemon().name("shutdown").unstarted(this::shutDown);
    private final Thread hook = new Thread(this::stop, "shutdown-hook");
    /**
     * Null until the start.
     */
    @Getter
    private ServerManager manager;
    /**
     * Null until the start.
     */
    @Getter
    private ServerBackups backups;
    private UsageMonitor usage;
    private boolean stopping;
    private long stoppingSince;
    /**
     * Whether nothing uses the data anymore.
     */
    private volatile boolean finished;

    ServerRuntime(Startup startup) {
        this(startup, Limits.DEFAULT);
    }

    ServerRuntime(Startup startup, Limits limits) {
        this(startup, limits, Clock.systemDefaultZone(), BACKUP_CHECK_INTERVAL);
    }

    /**
     * @param clock               tells when automatic backups are due
     * @param backupCheckInterval the time between two checks for that
     */
    ServerRuntime(Startup startup, Limits limits, Clock clock, Duration backupCheckInterval) {
        this.startup = startup;
        this.limits = limits;
        this.clock = clock;
        catalog = new VersionCatalog(configuration().downloads());
        modSources = new ModSources(storage().curseForgeKey());
        mods = new ServerMods(new ModCatalog(configuration().downloads(), modSources));
        scheduler = new BackupScheduler(clock, configuration().servers().backupRetryDelay());
        this.backupCheckInterval = backupCheckInterval;
    }

    AppStorage storage() {
        return startup.storage();
    }

    Configuration configuration() {
        return startup.configuration();
    }

    boolean isUnprotected() {
        return startup.isUnprotected();
    }

    /**
     * Loads the servers. After a failure, everything is released, so the user can solve the problem and start again
     * while the message is still open.
     *
     * @return the settings of the user
     */
    synchronized AppStorage.Settings start() throws IOException, UserException {
        if (stopping || manager != null) {
            throw new IllegalStateException("Already started");
        }
        try {
            startup.checkReserved();
            AppStorage.Settings settings = storage().loadSettings();
            modSources.enable(settings.modSources());
            manager = new ServerManager(storage(), configuration().servers());
            backups = new ServerBackups(manager, clock);
            usage = new UsageMonitor(configuration().servers().usageInterval(), manager::servers);
            Runtime.getRuntime().addShutdownHook(hook);
            // None while the application is closing. The window begins that long before the shutdown here.
            scheduler.start(() -> manager.closing() ? List.of() : manager.servers(), backupCheckInterval);
            return settings;
        } catch (UserException e) {
            close();
            throw e;
        } catch (IOException | RuntimeException | Error e) {
            // Logged here, because the log file is closed afterwards.
            LOG.error("The application cannot start", e);
            close();
            throw e;
        }
    }

    /**
     * Begins the shutdown and returns at once. Only the first call has an effect.
     */
    synchronized void requestStop() {
        if (stopping) {
            return;
        }
        stopping = true;
        stoppingSince = System.nanoTime();
        LOG.info("Spawnhelm closes");
        workers.shutdown();
        scheduler.shutdown();
        shutdown.start();
    }

    /**
     * Shuts down and waits for that. All callers share one shutdown and one time limit, so the main thread and the
     * shutdown hook do not wait one after the other. The data stays reserved, because the window may still be open.
     */
    void stop() {
        requestStop();
        try {
            if (!shutdown.join(remaining(limits.total()))) {
                LOG.warn("The shutdown is blocked, so the data stays reserved until the process ends");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Shuts down, and then closes the log files and lets another copy use the data. Call it when the window cannot save
     * anything anymore. If something has not ended in time, only the end of the process releases the data.
     */
    @Override
    public void close() {
        stop();
        if (finished) {
            release();
        }
    }

    private synchronized void release() {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException e) {
            // The process already ends, and the hook has nothing left to do.
        }
        startup.close();
    }

    private void shutDown() {
        try {
            finished = stopServers() && endWorkers();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!finished) {
            LOG.warn("Not everything has ended in time, so the data stays reserved until the process ends");
        }
    }

    /**
     * Returns whether all servers have stopped and nothing uses their files.
     */
    private boolean stopServers() throws InterruptedException {
        if (manager == null) {
            return true;
        }
        manager.beginClosing();
        await(
                limits.files(),
                () -> {
                    // Again each time, because a server can only stop after its backup.
                    manager.stopIdle();
                    return !manager.hasBusyServers();
                }
        );
        // Also those that are still being backed up. The unfinished backup is then discarded.
        manager.stopAll();
        return await(limits.servers(), () -> !manager.hasUnfinishedWork());
    }

    /**
     * Only called when no server is reserved and no list can be saved anymore, so an interruption cannot damage a world
     * or lose a server.
     */
    private boolean endWorkers() throws InterruptedException {
        if (usage != null) {
            usage.close();
        }
        if (awaitWorkers(limits.writes())) {
            return true;
        }
        workers.shutdownNow();
        scheduler.shutdownNow();
        return awaitWorkers(limits.reads());
    }

    private boolean awaitWorkers(Duration limit) throws InterruptedException {
        long begin = System.nanoTime();
        return workers.awaitTermination(limit)
                && scheduler.awaitTermination(limit.minusNanos(System.nanoTime() - begin));
    }

    private boolean await(Duration limit, BooleanSupplier condition) throws InterruptedException {
        while (!condition.getAsBoolean()) {
            if (!remaining(limit).isPositive()) {
                return false;
            }
            Thread.sleep(POLL_INTERVAL);
        }
        return true;
    }

    /**
     * What is left of a limit that began with the shutdown.
     */
    private Duration remaining(Duration limit) {
        return limit.minusNanos(System.nanoTime() - stoppingSince);
    }
}
