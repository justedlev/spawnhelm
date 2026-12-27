package io.github.justedlev.spawnkeeper.server;

import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The commands for one process of a server. A thread of its own writes them in the order in which they were added,
 * because writing blocks for as long as the server does not read its input. Nothing else ever waits for that.
 */
@RequiredArgsConstructor
final class ServerInput {

    /**
     * @param beforeWriting runs on the thread that writes
     */
    private record Command(String line, Runnable beforeWriting) {
    }

    private static final Runnable NOTHING = () -> {
    };

    private final ConsoleLog log;
    private final BlockingQueue<Command> commands = new LinkedBlockingQueue<>();
    private volatile boolean ended;

    /**
     * Also possible before {@link #start}. The command is then written first.
     */
    void add(String line) {
        add(line, NOTHING);
    }

    void add(String line, Runnable beforeWriting) {
        commands.add(new Command(line, beforeWriting));
    }

    void start(OutputStream output) {
        Thread writer = new Thread(() -> writeAll(output), "server-input");
        writer.setDaemon(true);
        writer.start();
    }

    /**
     * Drops the commands that are not written yet. A write that is blocked fails when the process ends.
     */
    void end() {
        ended = true;
        // Only wakes the thread.
        add("");
    }

    private void writeAll(OutputStream output) {
        try {
            Command command = commands.take();
            while (!ended) {
                command.beforeWriting().run();
                write(output, command.line());
                command = commands.take();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void write(OutputStream output, String line) {
        try {
            output.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            output.flush();
        } catch (IOException e) {
            // Usually, the process is exiting. Its end is reported by the thread that reads the output.
            if (!ended) {
                log.add("[Spawnkeeper] " + e.getMessage());
            }
        }
    }
}
