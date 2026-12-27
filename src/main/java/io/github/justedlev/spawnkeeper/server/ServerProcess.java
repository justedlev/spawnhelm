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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Runs a server and tracks its state from the process and its log. All methods are thread-safe.
 */
@Slf4j
public final class ServerProcess {

    private final Configuration configuration;
    private final ConsoleLog log;
    private final TreeSet<String> players = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private ServerState state = ServerState.STOPPED;
    private ServerProfile profile;
    private Process process;
    private Instant startedAt;
    private ServerAddress address;
    private boolean restartRequested;
    private boolean reserved;
    private boolean refusing;
    private boolean saved;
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
     * The address the server was started with, or empty if it is not active. The file may have changed since.
     */
    public synchronized Optional<ServerAddress> address() {
        return Optional.ofNullable(address).filter(current -> state.isActive());
    }

    public synchronized Duration uptime() {
        return state.isActive() ? Duration.between(startedAt, Instant.now()) : Duration.ZERO;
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
        return Optional.ofNullable(process).filter(current -> state.isActive()).map(Process::toHandle);
    }

    /**
     * Whether the last launch failed because the server needs a newer Java version.
     */
    public synchronized boolean needsNewerJava() {
        return unsupportedJava;
    }

    public synchronized void start(ServerProfile newProfile) throws UserException, IOException {
        if (state.isActive()) {
            throw new UserException("error.server.running");
        }
        checkAcceptsWork();
        if (reserved) {
            throw new UserException("error.server.busy");
        }
        restartsInRow = 0;
        try (var _ = LogScope.of(newProfile)) {
            launch(newProfile);
        }
    }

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
    synchronized void release() {
        reserved = false;
        restartIfRequested();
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

    public synchronized void kill() {
        if (state.isActive()) {
            restartRequested = false;
            state = ServerState.STOPPING;
            try (var _ = LogScope.of(profile)) {
                LOG.info("forced to stop");
            }
            process.destroyForcibly();
        }
    }

    public synchronized void send(String command) {
        String line = command.replaceAll("[\\r\\n]+", " ").trim();
        if (state.isActive() && !line.isEmpty()) {
            log.add("> " + line);
            write(line);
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
        send("save-all flush");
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

    private void requestStop() {
        if (state == ServerState.STARTING || state == ServerState.RUNNING) {
            state = ServerState.STOPPING;
            try (var _ = LogScope.of(profile)) {
                LOG.info(restartRequested ? "stopping for a restart" : "stopping");
            }
            log.add("> stop");
            write("stop");
        }
    }

    private void write(String line) {
        try {
            OutputStream input = process.getOutputStream();
            input.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            input.flush();
        } catch (IOException e) {
            // The process is exiting; its end is reported by the reader thread.
            log.add("[Spawnkeeper] " + e.getMessage());
        }
    }

    private void launch(ServerProfile newProfile) throws UserException, IOException {
        newProfile.validate();
        if (!Files.isRegularFile(newProfile.jarPath())) {
            throw new UserException("error.jar.missing", newProfile.jarPath());
        }
        ServerAddress newAddress = ServerAddress.of(newProfile.directoryPath());
        if (!Eula.isAccepted(newProfile.directoryPath())) {
            throw new UserException("error.eula");
        }
        List<String> command = LaunchCommand.of(newProfile);
        boolean canSave = ServerSoftware.detect(newProfile).savesOnRequest();
        Process started = new ProcessBuilder(command)
                .directory(newProfile.directoryPath().toFile())
                .redirectErrorStream(true)
                .start();
        profile = newProfile;
        process = started;
        address = newAddress;
        savesOnRequest = canSave;
        startedAt = Instant.now();
        restartRequested = false;
        unsupportedJava = false;
        players.clear();
        state = ServerState.STARTING;
        log.add("[Spawnkeeper] " + String.join(" ", command));
        LOG.info("started, process {}", started.pid());
        // The name of a thread is in the log file, so it must not contain the name of the server.
        Thread reader = new Thread(
                () -> {
                    try (var _ = LogScope.of(newProfile)) {
                        read(started);
                    }
                }, "server-output"
        );
        reader.setDaemon(true);
        reader.start();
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
        if (LogEvents.isSaved(line)) {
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

    private synchronized void exited(int code) {
        boolean crashed = state != ServerState.STOPPING && code != 0;
        crashes += crashed ? 1 : 0;
        boolean stable = uptime().compareTo(configuration.stableUptime()) > 0;
        state = crashed ? ServerState.CRASHED : ServerState.STOPPED;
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
        restartIfRequested();
    }

    private void restartIfRequested() {
        if (restartRequested && !reserved && !state.isActive()) {
            restartRequested = false;
            // Only a running server can be restarted by the user, and that is not a crash.
            boolean automatic = state == ServerState.CRASHED;
            try (var _ = LogScope.of(profile)) {
                try {
                    launch(profile);
                    automaticRestarts += automatic ? 1 : 0;
                } catch (UserException | IOException e) {
                    LOG.warn("the restart failed", e);
                    state = ServerState.CRASHED;
                    log.add("[Spawnkeeper] Restart failed: " + e.getMessage());
                }
            }
        }
    }
}
