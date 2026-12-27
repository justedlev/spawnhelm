package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.download.VersionCatalog;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.mods.catalog.ModCatalog;
import io.github.justedlev.spawnkeeper.mods.catalog.ServerMods;
import io.github.justedlev.spawnkeeper.server.BackupScheduler;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerBackups;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import io.github.justedlev.spawnkeeper.server.UsageMonitor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Everything of one run of the application that does not need a window: the reserved data, the servers, and the threads
 * that work with them. It creates them in {@link #start} and ends them in {@link #stop} and {@link #close}.
 *
 * <p>The window normally stops the servers before it closes, and asks the user meanwhile. {@link #stop} then finds
 * nothing to do. It also covers all other ends, such as a signal from the operating system, for which nobody can be
 * asked. Then it only waits for a limited time, and it never forces a server to stop.
 */
@Slf4j
final class ApplicationRuntime implements AutoCloseable {

    private static final Duration POLL_INTERVAL = Duration.ofMillis(50);

    /**
     * How long {@link #stop} waits for each group. The process ends after that, whether they have finished or not.
     *
     * @param work    backups, restores, and other work that has reserved a server
     * @param servers servers that were asked to stop
     * @param workers everything else in the background, which is interrupted
     */
    record Limits(Duration work, Duration servers, Duration workers) {

        /**
         * An update waits only one minute for the end of the process. By then, only the last limit is left.
         */
        static final Limits DEFAULT = new Limits(
                Duration.ofMinutes(5), Duration.ofMinutes(1), Duration.ofSeconds(10)
        );
    }

    private final Startup startup;
    private final Limits limits;
    private final Consumer<Thread> hooks;
    /**
     * Runs slow work of the window. Its threads never keep the process running. It has no limit of its own, because
     * {@code Background} limits heavy work, and the rest must never wait.
     */
    @Getter
    private final ExecutorService workers = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "background");
        thread.setDaemon(true);
        return thread;
    });
    /**
     * Only checks for automatic backups, and also makes them. Separate from the workers, so that they never wait for
     * other work.
     */
    private final ScheduledExecutorService backups;
    private final Thread hook = new Thread(this::stop, "shutdown");
    /**
     * Null until the start, like all services below.
     */
    @Getter
    private ServerManager manager;
    /**
     * For the user. The timer makes the automatic ones.
     */
    @Getter
    private ServerBackups serverBackups;
    @Getter
    private VersionCatalog catalog;
    @Getter
    private ServerMods mods;
    private UsageMonitor usage;
    private boolean stopped;
    /**
     * Whether something may still use the data after {@link #stop}.
     */
    private boolean unfinished;

    ApplicationRuntime(Startup startup) {
        this(startup, Limits.DEFAULT, Runtime.getRuntime()::addShutdownHook, createTimer());
    }

    /**
     * @param hooks   registers a thread that runs when the process is asked to end
     * @param backups runs the regular checks for automatic backups, and is shut down by this object. Tests use it to
     *                check at once.
     */
    ApplicationRuntime(Startup startup, Limits limits, Consumer<Thread> hooks, ScheduledExecutorService backups) {
        this.startup = startup;
        this.limits = limits;
        this.hooks = hooks;
        this.backups = backups;
    }

    /**
     * Its thread begins with the first task, and never keeps the process running.
     */
    static ScheduledExecutorService createTimer() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "backup-schedule");
            thread.setDaemon(true);
            return thread;
        });
    }

    AppStorage storage() {
        return startup.storage();
    }

    Configuration configuration() {
        return startup.configuration();
    }

    /**
     * Reserves the data, if this has not happened yet, and creates the services. After a failure, everything is
     * released, so the user can repair the files and start again while the message is still open.
     *
     * @return the settings of the user
     */
    synchronized AppStorage.Settings start() throws IOException, UserException {
        try {
            startup.reserve();
            AppStorage.Settings settings = storage().loadSettings();
            Configuration configuration = configuration();
            Clock clock = Clock.systemDefaultZone();
            manager = new ServerManager(storage(), configuration.servers());
            serverBackups = new ServerBackups(manager, clock);
            catalog = new VersionCatalog(configuration.services().mojang(), configuration.stallTimeout());
            mods = new ServerMods(new ModCatalog(configuration.services().modrinth(), configuration.stallTimeout()));
            usage = new UsageMonitor(configuration.usageInterval(), manager::servers);
            new BackupScheduler(clock, configuration.backupRetryDelay())
                    .start(backups, this::serversToBackUp);
            hooks.accept(hook);
            return settings;
        } catch (UserException e) {
            abandon();
            throw e;
        } catch (IOException | RuntimeException | Error e) {
            // Logged here, because the log file is closed afterwards.
            LOG.error("The application cannot start", e);
            abandon();
            throw e;
        }
    }

    /**
     * Ends a start that failed. No server and no other work has begun yet.
     */
    private void abandon() {
        stopped = true;
        endThreads();
        startup.close();
    }

    /**
     * None while the application is closing. An update that was accepted can still be canceled, so the checks go on.
     */
    private List<Server> serversToBackUp() {
        return manager.isClosing() ? List.of() : manager.servers();
    }

    /**
     * Refuses new work, lets work with the files of servers finish, stops the servers, and ends the threads, in this
     * order. Only the first call does it. Another one waits for it, so the window and the shutdown hook can both call
     * this at any time.
     */
    synchronized void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        // Until the opposite is known, also after an unexpected exception.
        unfinished = true;
        LOG.info("Spawnkeeper closes");
        workers.shutdown();
        // Also cancels the next check. One that has begun continues, because it may be making a backup.
        backups.shutdown();
        try {
            unfinished = !(stopServers() && endWorkers());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (unfinished) {
            LOG.warn("Not everything has ended in time, so the data stays reserved until the process ends");
        }
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException e) {
            // The process already ends, and the hook runs or waits for this method.
        }
    }

    /**
     * Returns whether all servers have stopped and nothing uses their files.
     */
    private boolean stopServers() throws InterruptedException {
        if (manager == null) {
            return true;
        }
        manager.close();
        await(limits.work(), () -> {
            // Again each time, because a server can only stop after its backup.
            manager.stopIdle();
            return !manager.hasBusyServers();
        });
        // Also those that are still being backed up. An unfinished backup is then discarded.
        manager.stopAll();
        return await(limits.servers(), () -> !manager.hasUnfinishedWork());
    }

    /**
     * Only called when no server is reserved, so an interruption cannot damage a world.
     */
    private boolean endWorkers() throws InterruptedException {
        endThreads();
        long end = System.nanoTime() + limits.workers().toNanos();
        return workers.awaitTermination(limits.workers().toNanos(), TimeUnit.NANOSECONDS)
                && backups.awaitTermination(end - System.nanoTime(), TimeUnit.NANOSECONDS);
    }

    private void endThreads() {
        if (usage != null) {
            usage.close();
        }
        backups.shutdownNow();
        workers.shutdownNow();
    }

    private static boolean await(Duration limit, BooleanSupplier condition) throws InterruptedException {
        long start = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - start >= limit.toNanos()) {
                return false;
            }
            Thread.sleep(POLL_INTERVAL);
        }
        return true;
    }

    /**
     * Stops everything, and then closes the log file and lets another copy use the data. Call it when the window cannot
     * save anything anymore. If something did not end in time, only the end of the process releases the data.
     */
    @Override
    public synchronized void close() {
        stop();
        if (!unfinished) {
            startup.close();
        }
    }
}
