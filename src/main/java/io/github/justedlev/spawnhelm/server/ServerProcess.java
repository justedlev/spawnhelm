package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Runs a server and tracks its state from the process and its log. All methods are thread-safe.
 *
 * <p>The lock of this object only protects the state. Everything that can block happens without it: a launch on the
 * thread that has asked for it, and writing to the server on the thread of {@link ServerInput}. Reading the state,
 * sending commands, stopping, and killing therefore never wait for a server or a drive that does not answer. Never call
 * {@link #start} or {@link #release} while holding the lock, because both can launch the server.
 */
@Slf4j
public final class ServerProcess {

    /**
     * One attempt to launch the server. What its process reports later belongs to the same attempt.
     *
     * @param input the commands for the new process, also those that are sent before it exists
     */
    private record Attempt(ServerProfile profile, ServerSession session, ServerInput input) {
    }

    private final ProcessIO io = new ProcessIO();
    @Getter
    private final ConsoleLog log;
    private final RestartPolicy restarts;
    /**
     * Only the last launch can be active, because the next one does not begin before it has ended.
     */
    private ServerSession session = ServerSession.none();
    private ServerProfile profile;
    /**
     * Null until the first launch, and during a launch as long as the new process does not exist.
     */
    private Process process;
    /**
     * Null until the first launch.
     */
    private ServerInput input;
    /**
     * Whether the process that is being created has to be killed as soon as it exists.
     */
    private boolean killRequested;
    private Instant startedAt;
    private ServerAddress address;
    private boolean reserved;
    /**
     * Whether the application ends, so that nothing new begins.
     */
    private boolean closing;
    private boolean savesOnRequest = true;
    private int crashes;
    private int automaticRestarts;

    ServerProcess(ServerSettings settings) {
        log = new ConsoleLog(settings.consoleLines());
        restarts = new RestartPolicy(settings.automaticRestarts(), settings.stableUptime());
    }

    public synchronized ServerState state() {
        return session.state();
    }

    public synchronized List<String> players() {
        return session.players();
    }

    /**
     * The address the server was started with, or empty if it is not active. The file may have changed since.
     */
    public synchronized Optional<ServerAddress> address() {
        return Optional.ofNullable(address).filter(current -> session.isActive());
    }

    public synchronized Duration uptime() {
        return session.isActive() && process != null ? Duration.between(startedAt, Instant.now()) : Duration.ZERO;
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
     * The running process of the server, or empty if the server is not active.
     */
    synchronized Optional<ProcessHandle> handle() {
        return Optional.ofNullable(process).filter(current -> session.isActive()).map(Process::toHandle);
    }

    /**
     * Whether the last launch failed because the server needs a newer Java version.
     */
    public synchronized boolean needsNewerJava() {
        return session.needsNewerJava();
    }

    /**
     * Launches the server on this thread. Returns without a process if the server is stopped or the application begins
     * to close before that process exists.
     */
    public void start(ServerProfile newProfile) throws UserException, IOException {
        Attempt attempt;
        synchronized (this) {
            if (session.isActive()) {
                throw new UserException("error.server.running");
            }
            checkNotClosing();
            if (reserved) {
                throw new UserException("error.server.busy");
            }
            restarts.reset();
            attempt = beginLaunch(newProfile, session.next());
        }
        try (var _ = LogScope.of(newProfile)) {
            launch(attempt);
        }
    }

    public synchronized void stop() {
        if (session.stop()) {
            requestStop("stopping");
        }
    }

    /**
     * Whether the server's files are being backed up, restored, or deleted.
     */
    public synchronized boolean isReserved() {
        return reserved;
    }

    /**
     * Reserves the server's files. Until {@link #release()}, no server process is launched. Fails during a launch
     * that has not created its process yet.
     */
    synchronized void reserve(boolean onlyStopped) throws UserException {
        checkNotClosing();
        if (reserved || session.isActive() && process == null) {
            throw new UserException("error.server.busy");
        }
        if (onlyStopped && session.isActive()) {
            throw new UserException("error.backup.running");
        }
        reserved = true;
    }

    /**
     * Reserves the world files of a running server. Returns false if it is not running or already reserved.
     */
    synchronized boolean reserveRunning() {
        if (closing || reserved || session.state() != ServerState.RUNNING) {
            return false;
        }
        reserved = true;
        return true;
    }

    /**
     * Ends the reservation and performs a restart that was waiting for it, on this thread.
     */
    void release() {
        Optional<Attempt> restart;
        synchronized (this) {
            reserved = false;
            restart = beginRestart();
        }
        restart.ifPresent(this::relaunch);
    }

    /**
     * Refuses to start the server and to reserve its files, and gives up a restart that is waiting and a launch that
     * has not begun to create its process. The process and the current reservation are not affected.
     */
    synchronized void beginClosing() {
        closing = true;
        session.cancelRestart();
    }

    private void checkNotClosing() throws UserException {
        if (closing) {
            throw new UserException("error.closing");
        }
    }

    /**
     * Stops the server and starts it again with the given profile. Does nothing while the application is closing.
     */
    public synchronized void restart(ServerProfile newProfile) {
        if (session.isActive() && !closing) {
            profile = newProfile;
            if (session.restart()) {
                requestStop("stopping for a restart");
            }
        }
    }

    public synchronized void kill() {
        if (session.isActive()) {
            session.stop();
            try (var _ = LogScope.of(profile)) {
                LOG.info("forced to stop");
            }
            if (process == null) {
                killRequested = true;
            } else {
                forceStop();
            }
        }
    }

    /**
     * Through the handle, because {@link Process#destroyForcibly} also closes the input of the process and waits for a
     * command that is being written.
     */
    private void forceStop() {
        process.toHandle().destroyForcibly();
    }

    /**
     * Sends a command to the server. Does not wait until the server gets it: the console shows it at once, and later
     * also if it could not be delivered.
     *
     * @throws UserException if the server is not running, or if it has not read the previous commands
     */
    public synchronized void send(String command) throws UserException {
        String line = command.replaceAll("[\\r\\n]+", " ").trim();
        if (line.isEmpty()) {
            return;
        }
        if (!session.isActive()) {
            throw new UserException("error.server.stopped");
        }
        if (input.isFull()) {
            throw new UserException("error.server.input");
        }
        input.add(line);
    }

    /**
     * Switches automatic saving on again after a backup, also if the server does not read its commands at the moment.
     */
    synchronized void resumeSaving() {
        if (session.isActive()) {
            input.add("save-on");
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
        if (!session.isActive()) {
            return false;
        }
        ServerSession saving = session;
        saving.beginSaving(input.add("save-all flush"));
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            while (!saving.saved() && saving.isActive()) {
                long remaining = (deadline - System.nanoTime()) / 1_000_000;
                if (remaining <= 0) {
                    break;
                }
                wait(remaining);
            }
        } finally {
            saving.endSaving();
        }
        try (var _ = LogScope.of(profile)) {
            LOG.debug(saving.saved() ? "saved its world" : "did not confirm that its world is saved");
        }
        return saving.saved();
    }

    private void requestStop(String reason) {
        try (var _ = LogScope.of(profile)) {
            LOG.info(reason);
        }
        input.add("stop");
    }

    /**
     * From now on, the server counts as active, so nothing else can start it or use its files.
     */
    private Attempt beginLaunch(ServerProfile newProfile, ServerSession newSession) {
        profile = newProfile;
        process = null;
        address = null;
        input = new ServerInput(log, io);
        killRequested = false;
        session = newSession;
        return new Attempt(newProfile, newSession, input);
    }

    /**
     * The slow part of a launch, without the lock.
     */
    private void launch(Attempt attempt) throws UserException, IOException {
        try {
            ProcessIO.Launch prepared = io.prepare(attempt.profile());
            if (canCreateProcess(prepared)) {
                launched(attempt, prepared, io.start(attempt.profile(), prepared.command()));
                return;
            }
        } catch (Throwable e) {
            failed(attempt);
            throw e;
        }
        LOG.info("not started, because it was stopped before");
        log.add("[Spawnhelm] Not started, because it was stopped before");
        Optional<Attempt> restart;
        synchronized (this) {
            attempt.session().canceled();
            endLaunch(attempt);
            restart = beginRestart();
        }
        restart.ifPresent(this::relaunch);
    }

    /**
     * Returns false if the server was stopped or the application began to close while the files were read.
     */
    private synchronized boolean canCreateProcess(ProcessIO.Launch prepared) {
        // Already now, so that another server that starts at the same time notices the port.
        address = prepared.address();
        savesOnRequest = prepared.savesOnRequest();
        return session.state() == ServerState.STARTING && !closing;
    }

    private synchronized void launched(Attempt attempt, ProcessIO.Launch prepared, Process started) {
        process = started;
        startedAt = Instant.now();
        attempt.session().processCreated();
        automaticRestarts += attempt.session().automatic() ? 1 : 0;
        log.add("[Spawnhelm] " + String.join(" ", prepared.command()));
        LOG.info("started, process {}", started.pid());
        if (killRequested) {
            forceStop();
        }
        attempt.input().start(started);
        // Last, because no event may come from a launch that fails here: another one could have begun by then. The name
        // of a thread is in the log file, so it must not contain the name of the server.
        Thread reader = new Thread(() -> read(attempt, started), "server-output");
        reader.setDaemon(true);
        reader.start();
    }

    private synchronized void failed(Attempt attempt) {
        if (process != null) {
            // Only possible if no thread could be created. The process exists, so it must not be forgotten.
            forceStop();
        }
        attempt.session().failed();
        endLaunch(attempt);
    }

    /**
     * What follows after a session has ended without the end of a process.
     */
    private void endLaunch(Attempt attempt) {
        attempt.input().close();
        notifyAll();
    }

    private void read(Attempt attempt, Process source) {
        try (var _ = LogScope.of(attempt.profile())) {
            readAll(attempt, source);
        }
    }

    private void readAll(Attempt attempt, Process source) {
        try (
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(source.getInputStream(), StandardCharsets.UTF_8))
        ) {
            String line;
            while ((line = reader.readLine()) != null) {
                handle(attempt, LogEvents.clean(line));
            }
        } catch (IOException e) {
            log.add("[Spawnhelm] " + e.getMessage());
        }
        try {
            exited(attempt, source.waitFor()).ifPresent(this::relaunch);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized void handle(Attempt attempt, String line) {
        log.add(line);
        ServerSession source = attempt.session();
        ServerState before = source.state();
        source.handle(line, attempt.input()::hasBegun);
        if (source.state() != before) {
            LOG.info("ready");
        }
        if (source.saved()) {
            notifyAll();
        }
    }

    /**
     * Returns the restart that follows, if any.
     */
    private synchronized Optional<Attempt> exited(Attempt attempt, int code) {
        ServerSession ended = attempt.session();
        Duration uptime = uptime();
        ended.exited(code);
        boolean crashed = ended.state() == ServerState.CRASHED;
        crashes += crashed ? 1 : 0;
        attempt.input().close();
        log.add("[Spawnhelm] Exit code: " + code);
        if (crashed) {
            LOG.warn("crashed, exit code {}{}", code, ended.needsNewerJava() ? ", needs a newer Java" : "");
        } else {
            LOG.info("stopped, exit code {}", code);
        }
        notifyAll();

        if (ended.canRestartAfterCrash() && profile.autoRestart() && !closing) {
            if (restarts.allowsRestart(uptime)) {
                ended.restartAfterCrash();
                LOG.info("automatic restart {} of {}", restarts.crashesInRow(), restarts.limit());
            } else {
                LOG.info("no automatic restart, too many crashes in a row");
            }
        }
        return beginRestart();
    }

    /**
     * Begins a restart that was requested and is possible now. The caller has to continue it with {@link #relaunch}
     * after it has released the lock.
     */
    private Optional<Attempt> beginRestart() {
        if (!session.restartRequested() || reserved || closing || session.isActive()) {
            return Optional.empty();
        }
        return Optional.of(beginLaunch(profile, session.nextRestart()));
    }

    private void relaunch(Attempt attempt) {
        try (var _ = LogScope.of(attempt.profile())) {
            try {
                launch(attempt);
            } catch (UserException | IOException | RuntimeException e) {
                LOG.warn("the restart failed", e);
                log.add("[Spawnhelm] Restart failed: " + e.getMessage());
            }
        }
    }
}
