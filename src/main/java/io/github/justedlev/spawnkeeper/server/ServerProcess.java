package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.mods.local.ServerSoftware;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Runs a server and tracks its state from the process and its log. All methods are thread-safe.
 *
 * <p>The lock of this object protects all fields, and is only held for short steps. What can take long happens outside:
 * reading the files of the server, creating its process, writing to it, and waiting for its output. So every method
 * returns at once, except {@link #start}, {@link #release}, which can begin a waiting restart, and {@link #save}.
 *
 * <p>A launch has three steps. {@link #begin} makes the server active, which refuses every other launch and the
 * reservation of a stopped server. The process is then created without the lock. At the end, {@link #attach},
 * {@link #cancelLaunch}, or {@link #failLaunch} takes over the result. Meanwhile, the server is active without a
 * process.
 */
@Slf4j
public final class ServerProcess {

    /**
     * Creates the process. Tests replace it to block a launch or to change the process.
     */
    @FunctionalInterface
    interface Launcher {
        Process start(ProcessBuilder builder) throws IOException;
    }

    /**
     * A launch in progress.
     *
     * @param before    the state to which a failed start returns
     * @param automatic whether it follows a crash
     */
    private record Launch(ServerProfile profile, ServerState before, boolean automatic) {
    }

    private final Configuration configuration;
    private final ConsoleLog log;
    private final TreeSet<String> players = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private volatile Launcher launcher = ProcessBuilder::start;
    private ServerState state = ServerState.STOPPED;
    private ServerProfile profile;
    /**
     * Null until the first launch has created one, and during every later launch.
     */
    private Process process;
    /**
     * Belongs to the current launch and its process, or to the last ones. Null before the first launch.
     */
    private ServerInput input;
    private Instant startedAt;
    private ServerAddress address;
    private boolean restartRequested;
    private boolean reserved;
    private boolean refusing;
    /**
     * Whether the process must be forced to stop as soon as it exists.
     */
    private boolean killed;
    private boolean saved;
    /**
     * Whether the command of the last {@link #save} has reached the server. An earlier confirmation is not for it.
     */
    private boolean saveWritten;
    private int saves;
    private boolean savesOnRequest = true;
    private boolean unsupportedJava;
    /**
     * Without a stable time in between.
     */
    private int restartsInRow;
    private int crashes;
    private int automaticRestarts;

    ServerProcess(Configuration configuration) {
        this.configuration = configuration;
        log = new ConsoleLog(configuration.consoleLines());
    }

    void setLauncher(Launcher launcher) {
        this.launcher = launcher;
    }

    public ConsoleLog log() {
        return log;
    }

    public synchronized ServerState state() {
        return state;
    }

    public synchronized List<String> players() {
        return List.copyOf(players);
    }

    /**
     * The address the server was started with, or empty if it is not active or its launch has not read the file yet.
     * The file may have changed since.
     */
    public synchronized Optional<ServerAddress> address() {
        return Optional.ofNullable(address).filter(current -> state.isActive());
    }

    public synchronized Duration uptime() {
        return state.isActive() && process != null ? Duration.between(startedAt, Instant.now()) : Duration.ZERO;
    }

    /**
     * When the server was last started, also if it has stopped since. Empty if this application has not started it.
     */
    public synchronized Optional<Instant> lastStart() {
        return Optional.ofNullable(startedAt);
    }

    /**
     * How often the server has crashed since this application was started.
     */
    public synchronized int crashes() {
        return crashes;
    }

    /**
     * How often the server was restarted after a crash since this application was started.
     */
    public synchronized int automaticRestarts() {
        return automaticRestarts;
    }

    /**
     * The running process of the server, or empty if there is none, also while it is being created.
     */
    synchronized Optional<ProcessHandle> handle() {
        return Optional.ofNullable(process).filter(current -> state.isActive()).map(Process::toHandle);
    }

    /**
     * Whether the last launch failed because the server needs a newer Java version.
     */
    public synchronized boolean needsNewerJava() {
        return unsupportedJava;
    }

    /**
     * Returns when the process exists, or when the start was canceled by {@link #stop}, {@link #kill}, or
     * {@link #restart}. This reads files, so it does not belong on the interface thread.
     */
    public void start(ServerProfile newProfile) throws UserException, IOException {
        Launch launch;
        synchronized (this) {
            if (state.isActive()) {
                throw new UserException("error.server.running");
            }
            checkAcceptsWork();
            if (reserved) {
                throw new UserException("error.server.busy");
            }
            restartsInRow = 0;
            launch = begin(newProfile, false);
        }
        try (var _ = LogScope.of(newProfile)) {
            launch(launch);
        } catch (Throwable e) {
            failLaunch(launch.before());
            throw e;
        }
    }

    /**
     * Asks the server to stop, after all commands that were sent before. A launch in progress is canceled if the
     * process does not exist yet.
     */
    public synchronized void stop() {
        restartRequested = false;
        requestStop();
    }

    /**
     * Whether the server's files are being backed up, restored, or deleted.
     */
    public synchronized boolean isReserved() {
        return reserved;
    }

    /**
     * Reserves the server's files. Until {@link #release()}, no server process is launched.
     */
    synchronized void reserve(boolean onlyStopped) throws UserException {
        checkAcceptsWork();
        if (reserved) {
            throw new UserException("error.server.busy");
        }
        if (onlyStopped && state.isActive()) {
            throw new UserException("error.backup.running");
        }
        reserved = true;
    }

    /**
     * Reserves the world files of a running server. Returns false if it is not running or already reserved.
     */
    synchronized boolean reserveRunning() {
        if (refusing || reserved || state != ServerState.RUNNING) {
            return false;
        }
        reserved = true;
        return true;
    }

    /**
     * Ends the reservation and performs a restart that was waiting for it.
     */
    void release() {
        Launch restart;
        synchronized (this) {
            reserved = false;
            restart = beginRestart();
        }
        relaunch(restart);
    }

    /**
     * Refuses to start the server and to reserve its files, or allows this again. A restart that is waiting is given
     * up. The process and the current reservation are not affected.
     */
    synchronized void refuseWork(boolean refuse) {
        refusing = refuse;
        if (refuse) {
            restartRequested = false;
        }
    }

    private void checkAcceptsWork() throws UserException {
        if (refusing) {
            throw new UserException("error.closing");
        }
    }

    /**
     * Stops the server and starts it again with the given profile. Does nothing while the application is closing.
     */
    public synchronized void restart(ServerProfile newProfile) {
        if (state.isActive() && !refusing) {
            profile = newProfile;
            restartRequested = true;
            requestStop();
        }
    }

    /**
     * Forces the server to stop. If a launch is in progress, its process is not created, or ends as soon as it exists.
     */
    public synchronized void kill() {
        if (state.isActive()) {
            restartRequested = false;
            killed = true;
            state = ServerState.STOPPING;
            try (var _ = LogScope.of(profile)) {
                LOG.info("forced to stop");
            }
            destroyIfKilled();
        }
    }

    private void destroyIfKilled() {
        if (killed && process != null) {
            // Process.destroyForcibly also closes the input, and would wait there for a write that is blocked.
            process.toHandle().destroyForcibly();
        }
    }

    /**
     * Sends a command after all earlier ones, without waiting until the server reads it.
     */
    public synchronized void send(String command) {
        String line = command.replaceAll("[\\r\\n]+", " ").trim();
        if (state.isActive() && !line.isEmpty()) {
            log.add("> " + line);
            input.add(line);
        }
    }

    /**
     * Whether {@link #save} can work with the server that was last started. Its file may have changed since, but that
     * does not change the running server.
     */
    synchronized boolean savesOnRequest() {
        return savesOnRequest;
    }

    /**
     * Asks the server to write the world to disk and waits until it confirms.
     */
    public synchronized boolean save(Duration timeout) throws InterruptedException {
        saved = false;
        saveWritten = false;
        int number = ++saves;
        if (state.isActive()) {
            log.add("> save-all flush");
            input.add("save-all flush", () -> saveWritten(number));
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!saved && state.isActive()) {
            long remaining = (deadline - System.nanoTime()) / 1_000_000;
            if (remaining <= 0) {
                break;
            }
            wait(remaining);
        }
        try (var _ = LogScope.of(profile)) {
            LOG.debug(saved ? "saved its world" : "did not confirm that its world is saved");
        }
        return saved;
    }

    /**
     * The command of an earlier save that nobody waits for anymore can still be written, and does not count.
     */
    private synchronized void saveWritten(int number) {
        saveWritten |= number == saves;
    }

    private void requestStop() {
        if (state == ServerState.STARTING || state == ServerState.RUNNING) {
            state = ServerState.STOPPING;
            try (var _ = LogScope.of(profile)) {
                LOG.info(restartRequested ? "stopping for a restart" : "stopping");
            }
            log.add("> stop");
            input.add("stop");
        }
    }

    /**
     * Makes the server active, so that nothing else can launch it. Only called with the lock, like
     * {@link #beginRestart}, and followed by {@link #launch} without the lock.
     */
    private Launch begin(ServerProfile newProfile, boolean automatic) {
        Launch launch = new Launch(newProfile, state, automatic);
        profile = newProfile;
        process = null;
        input = new ServerInput(log);
        address = null;
        restartRequested = false;
        killed = false;
        players.clear();
        state = ServerState.STARTING;
        return launch;
    }

    /**
     * Returns the restart that has to follow now, or null.
     */
    private Launch beginRestart() {
        if (!restartRequested || reserved || state.isActive()) {
            return null;
        }
        // Only a running server can be restarted by the user, and that is not a crash.
        return begin(profile, state == ServerState.CRASHED);
    }

    /**
     * Creates the process of a launch that has begun. If this fails, the caller has to call {@link #failLaunch}.
     */
    private void launch(Launch launch) throws UserException, IOException {
        ServerProfile launched = launch.profile();
        launched.validate();
        if (!Files.isRegularFile(launched.jarPath())) {
            throw new UserException("error.jar.missing", launched.jarPath());
        }
        ServerAddress newAddress = ServerAddress.of(launched.directoryPath());
        if (!Eula.isAccepted(launched.directoryPath())) {
            throw new UserException("error.eula");
        }
        List<String> command = LaunchCommand.of(launched);
        boolean canSave = ServerSoftware.detect(launched).savesOnRequest();
        if (!prepare(newAddress, canSave)) {
            LOG.info("the start was canceled");
            log.add("[Spawnkeeper] Start canceled");
            relaunch(cancelLaunch());
            return;
        }
        Process started = launcher.start(new ProcessBuilder(command)
                .directory(launched.directoryPath().toFile())
                .redirectErrorStream(true));
        try {
            attach(launch, started, command);
        } catch (Throwable e) {
            // For example, there is no memory for a new thread. Nobody would notice the end of this process.
            started.toHandle().destroyForcibly();
            throw e;
        }
    }

    /**
     * Shows other servers the address before the process exists, because they may be about to start as well.
     *
     * @return whether the process can be created, and not if the server was asked to stop meanwhile
     */
    private synchronized boolean prepare(ServerAddress newAddress, boolean canSave) {
        address = newAddress;
        savesOnRequest = canSave;
        return state == ServerState.STARTING;
    }

    /**
     * Takes over the new process. If the server was asked to stop meanwhile, that is the next command it gets.
     */
    private synchronized void attach(Launch launch, Process started, List<String> command) {
        process = started;
        startedAt = Instant.now();
        unsupportedJava = false;
        automaticRestarts += launch.automatic() ? 1 : 0;
        log.add("[Spawnkeeper] " + String.join(" ", command));
        LOG.info("started, process {}", started.pid());
        destroyIfKilled();
        input.start(started.getOutputStream());
        // The name of a thread is in the log file, so it must not contain the name of the server.
        Thread reader = new Thread(
                () -> {
                    try (var _ = LogScope.of(launch.profile())) {
                        read(started);
                    }
                }, "server-output"
        );
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * Ends a launch that was not allowed to create its process anymore.
     *
     * @return the restart that has to follow now, or null
     */
    private synchronized Launch cancelLaunch() {
        endLaunch(ServerState.STOPPED);
        return beginRestart();
    }

    /**
     * Also gives up a restart that was requested meanwhile, because it would fail again.
     */
    private synchronized void failLaunch(ServerState newState) {
        restartRequested = false;
        endLaunch(newState);
    }

    private void endLaunch(ServerState newState) {
        input.end();
        process = null;
        state = newState;
        notifyAll();
    }

    /**
     * @param restart null if there is nothing to do
     */
    private void relaunch(Launch restart) {
        if (restart == null) {
            return;
        }
        try (var _ = LogScope.of(restart.profile())) {
            try {
                launch(restart);
            } catch (Throwable e) {
                // Also unexpected ones. Otherwise, the server would seem to start forever.
                LOG.warn("the restart failed", e);
                log.add("[Spawnkeeper] Restart failed: " + e.getMessage());
                failLaunch(ServerState.CRASHED);
            }
        }
    }

    private void read(Process source) {
        try (
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(source.getInputStream(), StandardCharsets.UTF_8))
        ) {
            String line;
            while ((line = reader.readLine()) != null) {
                handle(LogEvents.clean(line));
            }
        } catch (IOException e) {
            log.add("[Spawnkeeper] " + e.getMessage());
        }
        try {
            exited(source.waitFor());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized void handle(String line) {
        log.add(line);
        if (state == ServerState.STARTING && LogEvents.isReady(line)) {
            state = ServerState.RUNNING;
            LOG.info("ready");
        }
        if (LogEvents.needsNewerJava(line)) {
            unsupportedJava = true;
        }
        if (saveWritten && LogEvents.isSaved(line)) {
            saved = true;
            notifyAll();
        }
        LogEvents.playerChange(line).ifPresent(change -> {
            if (change.joined()) {
                players.add(change.name());
            } else {
                players.remove(change.name());
            }
        });
    }

    private void exited(int code) {
        Launch restart;
        synchronized (this) {
            boolean crashed = state != ServerState.STOPPING && code != 0;
            crashes += crashed ? 1 : 0;
            boolean stable = uptime().compareTo(configuration.stableUptime()) > 0;
            state = crashed ? ServerState.CRASHED : ServerState.STOPPED;
            input.end();
            players.clear();
            log.add("[Spawnkeeper] Exit code: " + code);
            if (crashed) {
                LOG.warn("crashed, exit code {}{}", code, unsupportedJava ? ", needs a newer Java" : "");
            } else {
                LOG.info("stopped, exit code {}", code);
            }
            notifyAll();

            if (crashed && profile.autoRestart() && !unsupportedJava && !refusing) {
                restartsInRow = stable ? 1 : restartsInRow + 1;
                restartRequested = restartsInRow <= configuration.automaticRestarts();
                if (restartRequested) {
                    LOG.info("automatic restart {} of {}", restartsInRow, configuration.automaticRestarts());
                } else {
                    LOG.info("no automatic restart, too many crashes in a row");
                }
            }
            restart = beginRestart();
        }
        relaunch(restart);
    }
}
