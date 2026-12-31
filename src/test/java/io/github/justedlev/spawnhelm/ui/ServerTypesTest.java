package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.justedlev.spawnhelm.server.Workers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The files are not read here. Their names tell the type, and a file can keep its reader waiting.
 */
@Timeout(60)
class ServerTypesTest {

    @TempDir
    Path directory;

    /**
     * The test thread is the interface thread, and runs the actions when it wants to.
     */
    private final BlockingQueue<Runnable> interfaceThread = new LinkedBlockingQueue<>();
    private final Workers workers = new Workers();
    private final AtomicInteger detections = new AtomicInteger();
    /**
     * The files that do not answer yet, like those on a slow drive.
     */
    private final Map<String, CountDownLatch> blocked = new ConcurrentHashMap<>();
    private final ServerTypes types = new ServerTypes(new Background(workers, interfaceThread::add), this::detect);
    private ServerManager manager;

    @BeforeEach
    void createManager() throws Exception {
        manager = new ServerManager(AppStorage.inHome(directory), Configuration.defaults().servers());
    }

    @AfterEach
    void stopWorkers() {
        blocked.values().forEach(CountDownLatch::countDown);
        workers.shutdownNow();
    }

    private ServerSoftware detect(ServerProfile profile) {
        detections.incrementAndGet();
        String name = profile.jarName().replace(".jar", "");
        CountDownLatch latch = blocked.get(name);
        if (latch != null) {
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (name.equals("broken")) {
            throw new IllegalStateException("The drive is gone");
        }
        return new ServerSoftware(name, "1.21.8");
    }

    private Server add(String name, String type) throws Exception {
        Path folder = Files.createDirectory(directory.resolve(name));
        return manager.add(ServerProfile.create(name, Files.createFile(folder.resolve(type + ".jar"))));
    }

    private void choose(Server server, String type) throws Exception {
        Path jar = server.profile().directoryPath().resolve(type + ".jar");
        if (Files.notExists(jar)) {
            Files.createFile(jar);
        }
        ServerProfile current = server.profile();
        manager.update(
                server,
                new ServerProfile(
                        current.id(),
                        current.name(),
                        current.directory(),
                        type + ".jar",
                        current.minRamMb(),
                        current.maxRamMb(),
                        current.javaPath(),
                        current.javaArguments(),
                        current.serverArguments(),
                        current.serverWindow(),
                        current.skipOutdatedWarning(),
                        current.autoRestart()
                )
        );
    }

    private void refresh() {
        types.refresh(manager.servers());
    }

    private void report() throws InterruptedException {
        Runnable report = interfaceThread.poll(10, TimeUnit.SECONDS);
        assertNotNull(report, "Nothing was reported");
        report.run();
    }

    /**
     * Repeats what the window does all the time, and checks that nothing is read for it.
     */
    private void assertNothingStarts() throws InterruptedException {
        int before = detections.get();
        for (int i = 0; i < 20; i++) {
            refresh();
        }
        Thread.sleep(100);
        assertEquals(before, detections.get());
        assertTrue(interfaceThread.isEmpty());
    }

    private void awaitDetections(int expected) throws InterruptedException {
        while (detections.get() < expected) {
            Thread.sleep(5);
        }
        assertEquals(expected, detections.get());
    }

    @Test
    void detectsEachServerOnce() throws Exception {
        Server paper = add("First", "Paper");
        Server forge = add("Second", "NeoForge");
        Server unknown = add("Third", "Another");
        assertEquals(Optional.empty(), types.get(paper));
        refresh();
        refresh();
        for (int i = 0; i < 3; i++) {
            report();
        }
        assertEquals(Optional.of(ServerType.PAPER), types.get(paper));
        assertEquals(Optional.of(ServerType.NEOFORGE), types.get(forge));
        assertEquals(Optional.empty(), types.get(unknown));
        assertNothingStarts();
        assertEquals(3, detections.get());
    }

    @Test
    void detectsOtherFile() throws Exception {
        Server server = add("First", "Paper");
        refresh();
        report();
        choose(server, "Fabric");
        refresh();
        // The type of the previous file would be wrong.
        assertEquals(Optional.empty(), types.get(server));
        report();
        assertEquals(Optional.of(ServerType.FABRIC), types.get(server));
        assertNothingStarts();
    }

    @Test
    void ignoresLateResultOfPreviousFile() throws Exception {
        blocked.put("Paper", new CountDownLatch(1));
        Server server = add("First", "Paper");
        refresh();
        awaitDetections(1);
        choose(server, "Fabric");
        refresh();
        report();
        assertEquals(Optional.of(ServerType.FABRIC), types.get(server));
        blocked.get("Paper").countDown();
        report();
        assertEquals(Optional.of(ServerType.FABRIC), types.get(server));
        assertNothingStarts();
    }

    @Test
    void ignoresLateResultOfRemovedServer() throws Exception {
        blocked.put("Paper", new CountDownLatch(1));
        Server server = add("First", "Paper");
        refresh();
        awaitDetections(1);
        manager.remove(server);
        refresh();
        blocked.get("Paper").countDown();
        report();
        assertEquals(Optional.empty(), types.get(server));
        assertNothingStarts();
    }

    @Test
    void triesAgainAfterFailureOnlyWhenAsked() throws Exception {
        Server server = add("First", "Paper");
        refresh();
        report();
        choose(server, "broken");
        refresh();
        report();
        assertEquals(Optional.empty(), types.get(server));
        assertNothingStarts();

        types.outdate(server);
        refresh();
        report();
        assertEquals(3, detections.get());
        assertNothingStarts();
    }

    @Test
    void keepsTypeWhileSameFileIsReadAgain() throws Exception {
        Server server = add("First", "Paper");
        refresh();
        report();
        blocked.put("Paper", new CountDownLatch(1));
        // A drive that does not answer gets only one more request, however often the user selects the server.
        for (int i = 0; i < 5; i++) {
            types.outdate(server);
            refresh();
        }
        awaitDetections(2);
        assertEquals(Optional.of(ServerType.PAPER), types.get(server));
        blocked.get("Paper").countDown();
        report();
        // The file can have changed after it was read.
        refresh();
        report();
        assertEquals(3, detections.get());
        assertNothingStarts();
    }

    /**
     * Otherwise, many servers on a drive that does not answer would take the threads of all other work.
     */
    @Test
    void readsOnlyFewServersAtOnce() throws Exception {
        blocked.put("Quilt", new CountDownLatch(1));
        for (int i = 0; i < 10; i++) {
            add("Server " + i, "Quilt");
        }
        refresh();
        awaitDetections(ServerTypes.AT_ONCE);
        assertNothingStarts();
        blocked.get("Quilt").countDown();
        for (int i = 0; i < 10; i++) {
            report();
            refresh();
        }
        for (Server server : manager.servers()) {
            assertEquals(Optional.of(ServerType.QUILT), types.get(server));
        }
        assertEquals(10, detections.get());
    }

    @Test
    void waitsForWorkWithServerAndReadsAgainAfterwards() throws Exception {
        Server server = add("First", "Paper");
        server.whileStopped(() -> {
            assertNothingStarts();
            return null;
        });
        refresh();
        report();
        assertEquals(1, detections.get());

        server.whileStopped(() -> {
            assertNothingStarts();
            return null;
        });
        refresh();
        report();
        assertEquals(2, detections.get());
        assertNothingStarts();
    }

    @Test
    void readsAgainWhenServerStarts() throws Exception {
        Server server = manager.add(ServerProfile.create("First", FakeServer.createJar(directory)));
        Eula.setAccepted(directory, true);
        refresh();
        report();
        server.start();
        try {
            refresh();
            report();
            assertEquals(2, detections.get());
            assertNothingStarts();
        } finally {
            server.process().stop();
            while (server.process().state() != ServerState.STOPPED) {
                Thread.sleep(20);
            }
        }
        // Nothing has replaced the file at the end.
        assertNothingStarts();
    }

    /**
     * After a refused request, the window must not repeat it five times a second.
     */
    @Test
    void acceptsRefusedWork() throws Exception {
        CountDownLatch occupied = new CountDownLatch(1);
        Workers full = new Workers(new Workers.Limits(1, 1), new Workers.Limits(1, 1));
        Background background = new Background(full, interfaceThread::add);
        for (int i = 0; i < 2; i++) {
            background.run(
                    () -> {
                        occupied.await();
                        return null;
                    },
                    done -> {
                    },
                    error -> {
                    }
            );
        }
        Server server = add("First", "Paper");
        ServerTypes refused = new ServerTypes(background, this::detect);
        try {
            refused.refresh(manager.servers());
            report();
            refused.refresh(manager.servers());
            assertEquals(Optional.empty(), refused.get(server));
            assertTrue(interfaceThread.isEmpty());
        } finally {
            occupied.countDown();
            full.shutdownNow();
        }
    }
}
