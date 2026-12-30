package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ServerProfile;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Blocks one step of a server process until the test opens the gate, like a drive or a server that does not answer.
 */
public final class ProcessGate extends ProcessIO implements AutoCloseable {

    private enum Step {
        PREPARE, START, WRITE
    }

    private final Step step;
    /**
     * Which launch is blocked, beginning with 1. Not used for writing.
     */
    private final int launch;
    /**
     * The command that is blocked, or null.
     */
    private final String command;
    private final AtomicInteger launches = new AtomicInteger();
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch opened = new CountDownLatch(1);

    private ProcessGate(Step step, int launch, String command) {
        this.step = step;
        this.launch = launch;
        this.command = command;
    }

    /**
     * Blocks while the files of the server are read, before its process exists.
     */
    public static ProcessGate beforeLaunch(Server server, int launch) throws ReflectiveOperationException {
        return new ProcessGate(Step.PREPARE, launch, null).installIn(server);
    }

    /**
     * Blocks while the operating system creates the process.
     */
    public static ProcessGate duringLaunch(Server server, int launch) throws ReflectiveOperationException {
        return new ProcessGate(Step.START, launch, null).installIn(server);
    }

    public static ProcessGate beforeCommand(Server server, String command) throws ReflectiveOperationException {
        return new ProcessGate(Step.WRITE, 0, command).installIn(server);
    }

    private ProcessGate installIn(Server server) throws ReflectiveOperationException {
        install(server, this);
        return this;
    }

    static void install(Server server, ProcessIO replacement) throws ReflectiveOperationException {
        Field field = ServerProcess.class.getDeclaredField("io");
        field.setAccessible(true);
        field.set(server.process(), replacement);
    }

    public void awaitReached() throws InterruptedException {
        assertTrue(reached.await(20, TimeUnit.SECONDS), "The step has not begun");
    }

    public void open() {
        opened.countDown();
    }

    @Override
    public void close() {
        open();
    }

    @Override
    Launch prepare(ServerProfile profile) throws UserException, IOException {
        int number = launches.incrementAndGet();
        passIf(step == Step.PREPARE && number == launch);
        return super.prepare(profile);
    }

    @Override
    Process start(ServerProfile profile, List<String> command) throws IOException {
        passIf(step == Step.START && launches.get() == launch);
        return super.start(profile, command);
    }

    @Override
    void write(Process process, String line) throws IOException {
        passIf(step == Step.WRITE && line.equals(command));
        super.write(process, line);
    }

    private void passIf(boolean blocked) throws IOException {
        if (blocked) {
            reached.countDown();
            try {
                // A broken test must not leave a process behind forever.
                if (!opened.await(60, TimeUnit.SECONDS)) {
                    throw new IOException("The test did not open the gate");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }
}
