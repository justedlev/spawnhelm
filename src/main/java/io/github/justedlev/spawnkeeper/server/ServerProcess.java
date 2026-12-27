package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.mods.local.ServerSoftware;
import lombok.RequiredArgsConstructor;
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
 *
 * <p>Everything about one launch and its process is in its {@link Session}. The other fields belong to the server and
 * outlive its processes. No output can reach a later session: the thread that reads it reports the end of the process
 * only after the last line, and the next launch cannot begin before.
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

    /**
     * What belongs to one launch and its process. The next launch replaces all of it at once.
     */
    @RequiredArgsConstructor
    private static final class Session {

        private final ServerInput input;
        private final TreeSet<String> players = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        /**
         * Null until the launch has created it.
         */
        private Process process;
        /**
         * Null until the launch has read it.
         */
        private ServerAddress address;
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
    }

    private final ServerSettings settings;
    private final ConsoleLog log;
    private final RestartRule restarts;
    private volatile Launcher launcher = ProcessBuilder::start;
    private ServerState state = ServerState.STOPPED;
    private ServerProfile profile;
    /**
     * The current one or the last one. Before the first launch, it is empty.
     */
    private Session session;
    /**
     * When the last process was created, also while the next one is not created yet. Null before the first one.
     */
    private Instant startedAt;
    /**
     * Whether the server has to be launched again when it has ended and is not reserved.
     */
    private boolean restartRequested;
    private boolean reserved;
    private boolean refusing;
    private boolean savesOnRequest = true;
    /**
     * About the last process, like {@link #startedAt}.
     */
    private boolean unsupportedJava;
    private int crashes;
    private int automaticRestarts;

    ServerProcess(ServerSettings settings) {
        this.settings = settings;
        log = new ConsoleLog(settings.consoleLines());
        restarts = new RestartRule(settings);
        session = new Session(new ServerInput(log));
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
        return List.copyOf(session.players);
    }

    /**
     * The address the server was started with, or empty if it is not active or its launch has not read the file yet.
     * The file may have changed since.
     */
    public synchronized Optional<ServerAddress> address() {
        return Optional.ofNullable(session.address).filter(current -> state.isActive());
    }

    public synchronized Duration uptime() {
        return state.isActive() && session.process != null
                ? Duration.between(startedAt, Instant.now()) : Duration.ZERO;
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
        return Optional.ofNullable(session.process).filter(current -> state.isActive()).map(Process::toHandle);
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
            restarts.reset();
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
            session.killed = true;
            changeState(ServerState.STOPPING);
            try (var _ = LogScope.of(profile)) {
                LOG.info("forced to stop");
            }
            destroyIfKilled();
        }
    }

    private void destroyIfKilled() {
        if (session.killed && session.process != null) {
            // Process.destroyForcibly also closes the input, and would wait there for a write that is blocked.
            session.process.toHandle().destroyForcibly();
        }
    }

    /**
     * Sends a command after all earlier ones, without waiting until the server reads it.
     */
    public synchronized void send(String command) {
        String line = command.replaceAll("[\\r\\n]+", " ").trim();
        if (state.isActive() && !line.isEmpty()) {
            log.add("> " + line);
            session.input.add(line);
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
     * Asks the server to write the world to disk and waits until it confirms. Returns false if it does not, or if its
     * process ends before, also when a restart follows at once.
     */
    public synchronized boolean save(Duration timeout) throws InterruptedException {
        Session current = session;
        current.saved = false;
        current.saveWritten = false;
        int number = ++current.saves;
        if (state.isActive()) {
            log.add("> save-all flush");
            current.input.add("save-all flush", () -> saveWritten(current, number));
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!current.saved && current == session && state.isActive()) {
            long remaining = (deadline - System.nanoTime()) / 1_000_000;
            if (remaining <= 0) {
                break;
            }
            wait(remaining);
        }
        try (var _ = LogScope.of(profile)) {
            LOG.debug(current.saved ? "saved its world" : "did not confirm that its world is saved");
        }
        return current.saved;
    }

    /**
     * The command of an earlier save that nobody waits for anymore can still be written, and does not count.
     */
    private synchronized void saveWritten(Session source, int number) {
        source.saveWritten |= number == source.saves;
    }

    /**
     * The only place that changes the state. The check runs only in tests: in the application, a server with an
     * unexpected state is better than one that can never be started again.
     */
    private void changeState(ServerState next) {
        assert state.canBecome(next) : state + " cannot become " + next;
        state = next;
    }

    private void requestStop() {
        if (state == ServerState.STARTING || state == ServerState.RUNNING) {
            changeState(ServerState.STOPPING);
            try (var _ = LogScope.of(profile)) {
                LOG.info(restartRequested ? "stopping for a restart" : "stopping");
            }
            log.add("> stop");
            session.input.add("stop");
        }
    }

    /**
     * Makes the server active, so that nothing else can launch it. Only called with the lock, like
     * {@link #beginRestart}, and followed by {@link #launch} without the lock.
     */
    private Launch begin(ServerProfile newProfile, boolean automatic) {
        Launch launch = new Launch(newProfile, state, automatic);
        profile = newProfile;
        session = new Session(new ServerInput(log));
        restartRequested = false;
        changeState(ServerState.STARTING);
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
        session.address = newAddress;
        savesOnRequest = canSave;
        return state == ServerState.STARTING;
    }

    /**
     * Takes over the new process. If the server was asked to stop meanwhile, that is the next command it gets.
     */
    private synchronized void attach(Launch launch, Process started, List<String> command) {
        session.process = started;
        startedAt = Instant.now();
        unsupportedJava = false;
        automaticRestarts += launch.automatic() ? 1 : 0;
        log.add("[Spawnkeeper] " + String.join(" ", command));
        LOG.info("started, process {}", started.pid());
        destroyIfKilled();
        session.input.start(started.getOutputStream());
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
        session.input.end();
        changeState(newState);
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
            changeState(ServerState.RUNNING);
            LOG.info("ready");
        }
        if (LogEvents.needsNewerJava(line)) {
            unsupportedJava = true;
        }
        if (session.saveWritten && LogEvents.isSaved(line)) {
            session.saved = true;
            notifyAll();
        }
        LogEvents.playerChange(line).ifPresent(change -> {
            if (change.joined()) {
                session.players.add(change.name());
            } else {
                session.players.remove(change.name());
            }
        });
    }

    private void exited(int code) {
        Launch restart;
        synchronized (this) {
            Duration uptime = uptime();
            changeState(state.afterExit(code));
            session.input.end();
            session.players.clear();
            log.add("[Spawnkeeper] Exit code: " + code);
            if (state == ServerState.CRASHED) {
                crashes++;
                LOG.warn("crashed, exit code {}{}", code, unsupportedJava ? ", needs a newer Java" : "");
                decideRestart(uptime);
            } else {
                LOG.info("stopped, exit code {}", code);
            }
            notifyAll();
            restart = beginRestart();
        }
        relaunch(restart);
    }

    private void decideRestart(Duration uptime) {
        switch (restarts.decide(new RestartRule.Crash(uptime, profile.autoRestart(), unsupportedJava, refusing))) {
            case RESTART -> {
                restartRequested = true;
                LOG.info("automatic restart {} of {}", restarts.restartsInRow(), settings.automaticRestarts());
            }
            case TOO_MANY -> LOG.info("no automatic restart, too many crashes in a row");
            case NONE -> {
            }
        }
    }
}
