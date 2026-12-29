package io.github.justedlev.spawnhelm.ui;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Blocks the first reading or saving of one {@code server.properties} until the test opens the gate, like a drive that
 * does not answer. It ignores interruptions, as such a drive does.
 */
final class PropertiesGate extends PropertiesIO implements AutoCloseable {

    private final Path file;
    private final boolean saving;
    private final AtomicBoolean used = new AtomicBoolean();
    private final AtomicInteger saves = new AtomicInteger();
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch opened = new CountDownLatch(1);
    private final CountDownLatch passed = new CountDownLatch(1);
    private volatile IOException failure;

    private PropertiesGate(Path file, boolean saving) {
        this.file = file;
        this.saving = saving;
    }

    static PropertiesGate beforeReading(TestWindow window, Path file) throws Exception {
        return new PropertiesGate(file, false).installIn(window);
    }

    static PropertiesGate beforeSaving(TestWindow window, Path file) throws Exception {
        return new PropertiesGate(file, true).installIn(window);
    }

    private PropertiesGate installIn(TestWindow window) throws Exception {
        PropertiesController controller = window.properties();
        Field field = PropertiesController.class.getDeclaredField("io");
        field.setAccessible(true);
        TestWindow.onInterface(() -> {
            field.set(controller, this);
            return null;
        });
        return this;
    }

    void awaitReached() throws InterruptedException {
        assertTrue(reached.await(20, TimeUnit.SECONDS), "The step has not begun");
    }

    void open() {
        opened.countDown();
    }

    /**
     * Like {@link #open}, but the blocked step fails.
     */
    void fail(IOException error) {
        failure = error;
        open();
    }

    /**
     * Waits until the blocked step has ended. Its result can still be on its way to the window.
     */
    void awaitPassed() throws InterruptedException {
        assertTrue(passed.await(20, TimeUnit.SECONDS), "The step has not ended");
    }

    /**
     * How often saving has begun, for all files.
     */
    int saves() {
        return saves.get();
    }

    @Override
    public void close() {
        open();
    }

    @Override
    Content read(Path target) throws IOException {
        if (saving || !target.equals(file) || !used.compareAndSet(false, true)) {
            return super.read(target);
        }
        // Read first, so the late result is older than everything that happens meanwhile.
        Content content = super.read(target);
        pass();
        return content;
    }

    @Override
    void save(Path target, Map<String, String> changes) throws IOException {
        saves.incrementAndGet();
        if (saving && target.equals(file) && used.compareAndSet(false, true)) {
            pass();
        }
        super.save(target, changes);
    }

    private void pass() throws IOException {
        reached.countDown();
        // A broken test must not keep the thread forever.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        boolean interrupted = false;
        boolean open = false;
        while (!open && System.nanoTime() < deadline) {
            try {
                open = opened.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        passed.countDown();
        if (!open) {
            throw new IOException("The test did not open the gate");
        }
        if (failure != null) {
            throw failure;
        }
    }
}
