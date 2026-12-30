package io.github.justedlev.spawnhelm.server;

import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;

/**
 * The commands for one process of a server. A thread of its own writes them in their order, because a server that does
 * not read its input blocks the writing. That thread ends with the process.
 *
 * <p>Each process has its own instance, so a restarted server never gets commands that were meant for the previous
 * process. What was not written appears in the console.
 */
@RequiredArgsConstructor
final class ServerInput {

    /**
     * How many commands can wait. A server that works reads each of them at once.
     */
    static final int LIMIT = 128;

    private final ConsoleLog log;
    private final ProcessIO io;
    private final Queue<String> waiting = new ArrayDeque<>();
    private long added;
    private long begun;
    private boolean closed;

    /**
     * Begins to write. Commands can already be waiting.
     */
    void start(Process process) {
        // The name of a thread is in the log file, so it must not contain the name of the server.
        Thread.ofPlatform().daemon().name("server-input").start(() -> writeAll(process));
    }

    synchronized boolean isFull() {
        return waiting.size() >= LIMIT;
    }

    /**
     * Adds a command and returns at once. Does not check the limit: the few commands that stop a server or switch on
     * its saving must always be possible.
     *
     * @return the number of the command, for {@link #hasBegun}
     */
    synchronized long add(String line) {
        log.add("> " + line);
        waiting.add(line);
        notifyAll();
        return ++added;
    }

    /**
     * Whether the command has left the queue, so that the server can have answered it.
     */
    synchronized boolean hasBegun(long number) {
        return begun >= number;
    }

    /**
     * Gives up the commands that are still waiting, and ends the thread.
     */
    synchronized void close() {
        closed = true;
        List.copyOf(waiting).forEach(line -> log.add("[Spawnhelm] Not delivered: " + line));
        waiting.clear();
        notifyAll();
    }

    private void writeAll(Process process) {
        try {
            for (String line = next(); line != null; line = next()) {
                try {
                    io.write(process, line);
                } catch (IOException e) {
                    // Usually the process is exiting. The thread that reads its output reports the end.
                    log.add("[Spawnhelm] Not delivered: " + line + " (" + e.getMessage() + ")");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Waits for a command. Returns null after the end.
     */
    private synchronized String next() throws InterruptedException {
        while (waiting.isEmpty() && !closed) {
            wait();
        }
        if (closed) {
            return null;
        }
        begun++;
        return waiting.remove();
    }
}
