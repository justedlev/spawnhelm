package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.ProcessGate;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.justedlev.spawnhelm.server.Workers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs real processes, but no window. The thread of the test stands in for the JavaFX thread and handles a result only
 * when the test asks for it, so everything can happen in between.
 */
@Timeout(30)
class StartStepsTest {

    @TempDir
    Path directory;

    private final Texts texts = new Texts("en");
    private final BlockingQueue<Runnable> interfaceThread = new LinkedBlockingQueue<>();
    private final Workers workers = new Workers();
    /**
     * Everything that the user would notice, in this order.
     */
    private final List<String> events = new ArrayList<>();
    private final List<Throwable> errors = new ArrayList<>();
    private boolean confirmsPort = true;
    private boolean acceptsEula = true;
    /**
     * Happens while the question about the port is open.
     */
    private Runnable duringQuestion = () -> {
    };
    private boolean saving;
    /**
     * Receives whether saving has succeeded, or null if nobody waits for it.
     */
    private Consumer<Boolean> onSaved;
    private final UnsavedChanges unsavedChanges = new UnsavedChanges(
            names -> {
                throw new AssertionError("A start does not ask about unsaved changes");
            },
            () -> events.add("busy"),
            new UnsavedChanges.Form("form", () -> true, () -> saving, onEnd -> onSaved = onEnd)
    );
    private ServerManager manager;
    private Server server;
    private StartSteps steps;

    @BeforeEach
    void setUp() throws Exception {
        manager = new ServerManager(AppStorage.inHome(directory.resolve("home")), Configuration.defaults().servers());
        server = add("First");
        steps = new StartSteps(
                manager,
                new Background(workers, interfaceThread::add),
                texts,
                unsavedChanges,
                (message, action) -> {
                    events.add(message + " " + action);
                    duringQuestion.run();
                    return confirmsPort;
                },
                () -> {
                    events.add("eula");
                    return acceptsEula;
                },
                (failed, error) -> {
                    // The button must work again as soon as the user has read the error.
                    assertFalse(steps.isStarting(server));
                    events.add("error");
                    errors.add(error);
                },
                () -> events.add(steps.isStarting(server) ? "refresh while starting" : "refresh"),
                started -> events.add("started " + started.profile().name())
        );
    }

    @AfterEach
    void tearDown() throws Exception {
        // First, because a failed test can leave a launch behind, which would begin after the servers have ended.
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
        manager.killAll();
        while (manager.hasActiveServers()) {
            Thread.sleep(20);
        }
    }

    private Server add(String name) throws Exception {
        Path folder = Files.createDirectory(directory.resolve(name));
        Eula.setAccepted(folder, true);
        return manager.add(ServerProfile.create(name, FakeServer.createJar(folder)));
    }

    /**
     * Waits for the end of one step in the background, and handles its result.
     */
    private void handleResult() throws InterruptedException {
        nextResult().run();
    }

    private Runnable nextResult() throws InterruptedException {
        Runnable result = interfaceThread.poll(30, TimeUnit.SECONDS);
        assertNotNull(result, "Nothing was reported");
        return result;
    }

    private void awaitState(ServerState state) throws InterruptedException {
        awaitState(server, state);
    }

    private static void awaitState(Server server, ServerState state) throws InterruptedException {
        while (server.process().state() != state) {
            Thread.sleep(20);
        }
    }

    private Instant launch(Server server) throws Exception {
        server.start();
        awaitState(server, ServerState.RUNNING);
        return lastStart(server);
    }

    private static Instant lastStart(Server server) {
        return server.process().lastStart().orElseThrow();
    }

    /**
     * Runs another server with the same port, so there is a question.
     */
    private void occupyPort() throws Exception {
        launch(add("Second"));
    }

    private String question(String action) {
        return texts.get("port.confirm", "Second", 25565, "First") + " " + texts.get(action);
    }

    private Path folder() {
        return server.profile().directoryPath();
    }

    /**
     * Fails if the start goes on, or if another one would be ignored.
     */
    private void assertNotStarted() {
        assertFalse(steps.isStarting(server));
        assertTrue(interfaceThread.isEmpty());
        assertEquals(ServerState.STOPPED, server.process().state());
    }

    private void assertNotRestarted(Instant started) {
        assertTrue(interfaceThread.isEmpty());
        assertEquals(ServerState.RUNNING, server.process().state());
        assertEquals(started, lastStart(server));
    }

    @Test
    void startsWithoutQuestions() throws Exception {
        steps.start(server);
        assertEquals(List.of("refresh while starting"), events);
        handleResult();
        assertTrue(steps.isStarting(server));
        handleResult();
        assertEquals(List.of("refresh while starting", "started First", "refresh"), events);
        assertFalse(steps.isStarting(server));
        awaitState(ServerState.RUNNING);
    }

    @Test
    void asksAboutPortBeforeEula() throws Exception {
        occupyPort();
        Eula.setAccepted(folder(), false);
        steps.start(server);
        handleResult();
        assertEquals(List.of("refresh while starting", question("port.start"), "eula"), events);
        handleResult();
        assertTrue(Eula.isAccepted(folder()));
        awaitState(ServerState.RUNNING);
    }

    @Test
    void refusedPortEndsStart() throws Exception {
        occupyPort();
        Eula.setAccepted(folder(), false);
        confirmsPort = false;
        steps.start(server);
        handleResult();
        assertEquals(List.of("refresh while starting", question("port.start"), "refresh"), events);
        assertNotStarted();
    }

    @Test
    void refusedEulaEndsStartUntilNextClick() throws Exception {
        Eula.setAccepted(folder(), false);
        acceptsEula = false;
        steps.start(server);
        handleResult();
        assertEquals(List.of("refresh while starting", "eula", "refresh"), events);
        assertNotStarted();
        assertFalse(Eula.isAccepted(folder()));

        acceptsEula = true;
        steps.start(server);
        handleResult();
        handleResult();
        awaitState(ServerState.RUNNING);
    }

    @Test
    void secondStartDoesNothing() throws Exception {
        occupyPort();
        duringQuestion = () -> steps.start(server);
        steps.start(server);
        steps.start(server);
        handleResult();
        steps.start(server);
        handleResult();
        assertEquals(List.of("refresh while starting", question("port.start"), "started First", "refresh"), events);
        assertTrue(interfaceThread.isEmpty());
    }

    @Test
    void otherServerCanStartMeanwhile() throws Exception {
        Server other = add("Second");
        steps.start(server);
        assertFalse(steps.isStarting(other));
        steps.start(other);
        assertTrue(steps.isStarting(other));
        for (int i = 0; i < 4; i++) {
            handleResult();
        }
        assertTrue(events.containsAll(List.of("started First", "started Second")));
    }

    @Test
    void startWaitsForSaving() throws Exception {
        saving = true;
        steps.start(server);
        assertTrue(steps.isStarting(server));
        assertNotNull(onSaved);
        // Longer than a check takes.
        assertNull(interfaceThread.poll(300, TimeUnit.MILLISECONDS));
        onSaved.accept(true);
        handleResult();
        handleResult();
        awaitState(ServerState.RUNNING);
    }

    @Test
    void failedSavingEndsStart() {
        saving = true;
        steps.start(server);
        onSaved.accept(false);
        assertEquals(List.of("refresh while starting", "refresh"), events);
        assertNotStarted();
    }

    @Test
    void startIsRefusedWhileAnotherActionWaits() {
        saving = true;
        unsavedChanges.afterSaving(() -> events.add("other"), () -> events.add("other stays"));
        steps.start(server);
        assertEquals(List.of("refresh while starting", "refresh", "busy"), events);
        assertNotStarted();
    }

    @Test
    void removedServerIsForgottenWithoutQuestions() throws Exception {
        Eula.setAccepted(folder(), false);
        steps.start(server);
        Runnable checked = nextResult();
        manager.remove(server);
        checked.run();
        assertEquals(List.of("refresh while starting", "refresh"), events);
        assertNotStarted();
    }

    @Test
    void exitWhileFilesAreReadEndsStartWithoutQuestions() throws Exception {
        Eula.setAccepted(folder(), false);
        steps.start(server);
        Runnable checked = nextResult();
        manager.beginClosing();
        checked.run();
        assertEquals(List.of("refresh while starting", "refresh"), events);
        assertNotStarted();
    }

    @Test
    void refusalBecauseOfExitShowsNoError() throws Exception {
        occupyPort();
        duringQuestion = manager::beginClosing;
        steps.start(server);
        handleResult();
        handleResult();
        assertEquals(List.of("refresh while starting", question("port.start"), "refresh"), events);
        assertNotStarted();
    }

    @Test
    void failedCheckEndsStart() throws Exception {
        Files.delete(folder().resolve("eula.txt"));
        Files.createDirectory(folder().resolve("eula.txt"));
        steps.start(server);
        handleResult();
        assertEquals(List.of("refresh while starting", "refresh", "error"), events);
        assertInstanceOf(IOException.class, errors.getFirst());
        assertNotStarted();
    }

    @Test
    void failedLaunchEndsStart() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeLaunch(server, 1)) {
            steps.start(server);
            handleResult();
            gate.awaitReached();
            assertTrue(steps.isStarting(server));
            Files.delete(folder().resolve("my server.jar"));
            gate.open();
            handleResult();
        }
        assertEquals(List.of("refresh while starting", "refresh", "error"), events);
        assertNotStarted();
    }

    @Test
    void restartsAfterQuestion() throws Exception {
        Instant started = launch(server);
        occupyPort();
        duringQuestion = () -> assertNotRestarted(started);
        steps.restart(server);
        assertFalse(steps.isStarting(server));
        handleResult();
        assertEquals(List.of(question("port.restart"), "refresh"), events);
        while (lastStart(server).equals(started)) {
            Thread.sleep(20);
        }
        awaitState(ServerState.RUNNING);
    }

    @Test
    void refusedPortKeepsServerRunning() throws Exception {
        Instant started = launch(server);
        occupyPort();
        confirmsPort = false;
        steps.restart(server);
        handleResult();
        assertEquals(List.of(question("port.restart"), "refresh"), events);
        assertNotRestarted(started);

        // Another click asks again.
        steps.restart(server);
        handleResult();
        assertEquals(4, events.size());
    }

    @Test
    void secondRestartDoesNothing() throws Exception {
        launch(server);
        occupyPort();
        confirmsPort = false;
        duringQuestion = () -> steps.restart(server);
        steps.restart(server);
        steps.restart(server);
        handleResult();
        assertEquals(List.of(question("port.restart"), "refresh"), events);
        assertTrue(interfaceThread.isEmpty());
    }

    @Test
    void failedSavingEndsRestart() throws Exception {
        Instant started = launch(server);
        saving = true;
        steps.restart(server);
        onSaved.accept(false);
        assertEquals(List.of(), events);
        assertNotRestarted(started);

        saving = false;
        steps.restart(server);
        handleResult();
        assertEquals(List.of("refresh"), events);
    }

    @Test
    void serverThatStopsBeforeQuestionIsNotRestarted() throws Exception {
        Instant started = launch(server);
        occupyPort();
        steps.restart(server);
        Runnable checked = nextResult();
        server.process().stop();
        checked.run();
        awaitState(ServerState.STOPPED);
        assertEquals(List.of("refresh"), events);
        assertEquals(started, lastStart(server));
    }

    /**
     * The server has not ended yet when the user agrees, so a restart would still be possible.
     */
    @Test
    void serverThatStopsDuringQuestionIsNotRestarted() throws Exception {
        try (ProcessGate gate = ProcessGate.beforeCommand(server, "stop")) {
            Instant started = launch(server);
            occupyPort();
            duringQuestion = server.process()::stop;
            steps.restart(server);
            handleResult();
            assertEquals(List.of(question("port.restart"), "refresh"), events);
            gate.awaitReached();
            assertEquals(ServerState.STOPPING, server.process().state());
            gate.open();
            // A restart would follow without a moment in this state.
            awaitState(ServerState.STOPPED);
            assertEquals(started, lastStart(server));
        }
    }
}
