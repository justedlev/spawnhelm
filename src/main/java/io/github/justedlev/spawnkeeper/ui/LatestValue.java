package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.server.LogScope;
import io.github.justedlev.spawnkeeper.server.Server;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Optional;

/**
 * Reads something about the shown server in the background, and again from time to time. Only one reading runs at once.
 * All methods belong to the interface thread.
 */
@Slf4j
final class LatestValue<T> {

    /**
     * Reads the value on a background thread. It should stop when it is interrupted.
     */
    @FunctionalInterface
    interface Reader<T> {
        T read(Server server) throws Exception;
    }

    private final Background background;
    private final Duration pause;
    private final Reader<T> reader;
    /**
     * The server of the value, or null.
     */
    private Server server;
    /**
     * Null until it is known.
     */
    private T value;
    /**
     * Null while nothing is read.
     */
    private Background.Task reading;
    private boolean outdated = true;
    private long readAt;

    /**
     * @param pause the time between the end of one reading and the beginning of the next
     */
    LatestValue(Background background, Duration pause, Reader<T> reader) {
        this.background = background;
        this.pause = pause;
        this.reader = reader;
    }

    /**
     * Reads the value if it is time for it. Call this regularly.
     *
     * @param current the shown server, or null if there is none
     * @param allowed whether the value may be read now. If not, a reading in progress stops, and the next one begins as
     *                soon as it is allowed again. The last value stays.
     */
    void refresh(Server current, boolean allowed) {
        if (current != server) {
            stop();
            server = current;
            value = null;
        }
        if (server == null || !allowed) {
            stop();
        } else if (reading == null && (outdated || System.nanoTime() - readAt >= pause.toNanos())) {
            start();
        }
    }

    Optional<T> get() {
        return Optional.ofNullable(value);
    }

    private void stop() {
        outdated = true;
        if (reading != null) {
            reading.cancel();
            reading = null;
        }
    }

    private void start() {
        Server target = server;
        reading = background.run(
                () -> reader.read(target), this::finish, error -> {
                    try (var _ = LogScope.of(target.profile())) {
                        LOG.error("The value of the server was not read", error);
                    }
                    finish(null);
                }
        );
    }

    /**
     * Never called for a reading that was stopped.
     */
    private void finish(T result) {
        reading = null;
        outdated = false;
        readAt = System.nanoTime();
        value = result;
    }
}
