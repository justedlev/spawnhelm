package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.Theme;
import io.github.justedlev.spawnkeeper.server.BlockedLaunch;
import io.github.justedlev.spawnkeeper.server.FakeServer;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import io.github.justedlev.spawnkeeper.server.ServerState;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(JavaFxExtension.class)
@Timeout(120)
class ExitStepsTest {

    @TempDir
    Path directory;

    private final Texts texts = new Texts("en");
    private final AtomicInteger ends = new AtomicInteger();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Background background = new Background(workers);
    private Server server;
    private ExitSteps exit;

    @BeforeEach
    void setUp() throws Exception {
        ServerManager manager = new ServerManager(
                AppStorage.inHome(directory.resolve("home")),
                Configuration.defaults().servers()
        );
        Path jar = FakeServer.createJar(Files.createDirectory(directory.resolve("server")));
        Eula.setAccepted(jar.getParent(), true);
        server = manager.add(ProfileFactory.create("First", jar));
        exit = TestWindow.onInterface(() ->
                new ExitSteps(
                        manager, background, new Dialogs(
                        new Stage(), texts,
                        new Themes(
                                Theme.DARK, new SimpleObjectProperty<>(ColorScheme.DARK), theme -> {
                        }
                        )
                ),
                        texts, ends::incrementAndGet
                ));
    }

    @AfterEach
    void stopServer() throws Exception {
        workers.shutdownNow();
        server.process().kill();
        awaitState(ServerState.STOPPED);
    }

    /**
     * It would otherwise fail when its turn comes, and its error would keep the window open.
     */
    @Test
    void exitDropsWaitingWork() throws Exception {
        startServer();
        CountDownLatch finish = new CountDownLatch(1);
        AtomicInteger begun = new AtomicInteger();
        AtomicInteger canceled = new AtomicInteger();
        List<Background.Task> waiting = TestWindow.onInterface(() -> Stream.generate(() -> {
            Background.Task task = background.run(
                    Background.Load.FILES, null, () -> {
                        begun.incrementAndGet();
                        finish.await();
                        return null;
                    }, result -> {
                    }, error -> {
                    }
            );
            task.onCanceled(canceled::incrementAndGet);
            return task;
        }).limit(3).filter(Background.Task::isWaiting).toList());
        assertEquals(1, waiting.size());
        TestWindow.awaitTrue("The other work did not begin", () -> begun.get() == 2);

        assertFalse(requestAndAnswer("action.cancel"));
        assertTrue(waiting.getFirst().isWaiting());
        assertTrue(requestAndAnswer("exit.stop"));
        assertTrue(waiting.getFirst().isCanceled());
        assertFalse(background.hasWaiting());
        finish.countDown();
        TestWindow.awaitTrue("The view was not told", () -> canceled.get() == 1);
        assertEquals(2, begun.get());
    }

    @Test
    void endsAtOnceIfNothingIsRunning() throws Exception {
        assertFalse(TestWindow.onInterface(exit::request));
        assertEquals(1, ends.get());
        assertFalse(exit.isAccepted());
    }

    @Test
    void keepsRunningIfCanceled() throws Exception {
        startServer();
        assertFalse(requestAndAnswer("action.cancel"));
        assertFalse(exit.isAccepted());
        assertEquals(ServerState.RUNNING, server.process().state());
        assertEquals(0, ends.get());
    }

    @Test
    void endsOnlyAfterServersHaveStopped() throws Exception {
        startServer();
        assertTrue(requestAndAnswer("exit.stop"));
        assertTrue(exit.isAccepted());
        assertEquals(0, ends.get());

        TestWindow.awaitTrue(
                "The application did not end", () -> {
                    boolean ended = exit.proceed();
                    assertEquals(ended ? 1 : 0, ends.get());
                    assertFalse(ended && server.process().state().isActive());
                    return ended;
                }
        );
    }

    @Test
    void forcesServersToStopIfAskedAgain() throws Exception {
        startServer();
        assertTrue(requestAndAnswer("exit.stop"));
        assertFalse(requestAndAnswer("exit.keep-waiting"));
        assertEquals(ServerState.RUNNING, server.process().state());
        // Nothing has asked the server to stop yet, so only the force can end it.
        assertFalse(requestAndAnswer("exit.force"));
        awaitState(ServerState.STOPPED);
        assertEquals(0, ends.get());
    }

    @Test
    void asksAndWaitsDuringLaunch() throws Exception {
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var started = launchInBackground(launch);
            assertFalse(requestAndAnswer("action.cancel"));
            assertTrue(requestAndAnswer("exit.stop"));
            assertFalse(TestWindow.onInterface(exit::proceed));
            assertEquals(ServerState.STOPPING, server.process().state());
            assertFalse(TestWindow.onInterface(exit::proceed));
            launch.close();
            started.get();
        }
        TestWindow.awaitTrue("The application did not end", exit::proceed);
        assertFalse(server.process().state().isActive());
        assertEquals(1, ends.get());
    }

    @Test
    void updateWaitsForLaunch() throws Exception {
        AtomicInteger updates = new AtomicInteger();
        try (BlockedLaunch launch = new BlockedLaunch(server)) {
            var started = launchInBackground(launch);
            TestWindow.onInterface(() -> {
                exit.acceptUpdate(updates::incrementAndGet);
                return null;
            });
            assertFalse(TestWindow.onInterface(exit::proceed));
            assertEquals(0, updates.get());
            launch.close();
            started.get();
        }
        TestWindow.awaitTrue("The update did not begin", exit::proceed);
        assertFalse(server.process().state().isActive());
        assertEquals(1, updates.get());
    }

    /**
     * These steps run on the interface thread, which must not wait for the server.
     */
    @Test
    void stopsAndForcesServerThatIgnoresInput() throws Exception {
        startServer();
        server.process().send("ignore input");
        server.process().send(FakeServer.LARGE_COMMAND);
        assertTrue(requestAndAnswer("exit.stop"));
        assertFalse(TestWindow.onInterface(exit::proceed));
        assertFalse(TestWindow.onInterface(exit::proceed));
        assertEquals(ServerState.STOPPING, server.process().state());
        assertFalse(requestAndAnswer("exit.force"));
        TestWindow.awaitTrue("The application did not end", exit::proceed);
        assertEquals(1, ends.get());
    }

    private Future<?> launchInBackground(BlockedLaunch launch) throws InterruptedException {
        Future<?> started = workers.submit(() -> {
            server.start();
            return null;
        });
        launch.awaitReached();
        return started;
    }

    @Test
    void installsUpdateOnlyAfterServersHaveStopped() throws Exception {
        startServer();
        AtomicInteger updates = new AtomicInteger();
        TestWindow.onInterface(() -> {
            exit.acceptUpdate(updates::incrementAndGet);
            return null;
        });
        TestWindow.awaitTrue(
                "The update did not begin", () -> {
                    boolean begun = exit.proceed();
                    assertEquals(begun ? 1 : 0, updates.get());
                    assertFalse(begun && server.process().state().isActive());
                    return begun;
                }
        );
        // The installation begins in the background, and nothing may end the application or repeat it meanwhile.
        assertTrue(TestWindow.onInterface(exit::proceed));
        assertFalse(TestWindow.onInterface(exit::request));
        assertEquals(1, updates.get());
        assertEquals(0, ends.get());
        TestWindow.onInterface(() -> {
            exit.finish();
            return null;
        });
        assertEquals(1, ends.get());
    }

    @Test
    void installsUpdateOnlyAfterOtherWorkHasEnded() throws Exception {
        AtomicInteger updates = new AtomicInteger();
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CompletableFuture<String> work = CompletableFuture.supplyAsync(() -> {
            try {
                return server.whileStopped(() -> {
                    begun.countDown();
                    finish.await();
                    return "done";
                });
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        begun.await();
        TestWindow.onInterface(() -> {
            exit.acceptUpdate(updates::incrementAndGet);
            return null;
        });
        assertFalse(TestWindow.onInterface(exit::proceed));
        assertEquals(0, updates.get());
        finish.countDown();
        assertEquals("done", work.get());
        assertTrue(TestWindow.onInterface(exit::proceed));
        assertEquals(1, updates.get());
        // Nothing can begin while the new version is installed.
        assertEquals("error.closing", assertThrows(UserException.class, server::start).key());
    }

    @Test
    void continuesAfterFailedUpdate() throws Exception {
        TestWindow.onInterface(() -> {
            exit.acceptUpdate(exit::cancel);
            return exit.proceed();
        });
        assertFalse(exit.isAccepted());
        assertEquals(0, ends.get());
        startServer();
        assertFalse(requestAndAnswer("action.cancel"));
        assertEquals(ServerState.RUNNING, server.process().state());
    }

    @Test
    void updateWaitsForOpenDialogs() throws Exception {
        AtomicInteger updates = new AtomicInteger();
        Dialog<Void> dialog = TestWindow.onInterface(() -> {
            Dialog<Void> open = new Dialog<>();
            open.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
            open.show();
            exit.acceptUpdate(updates::incrementAndGet);
            return open;
        });
        assertFalse(TestWindow.onInterface(exit::proceed));
        assertEquals(0, updates.get());
        TestWindow.onInterface(() -> {
            dialog.close();
            return null;
        });
        TestWindow.awaitTrue("The update did not begin", exit::proceed);
        assertEquals(1, updates.get());
    }

    private void startServer() throws Exception {
        server.start();
        awaitState(ServerState.RUNNING);
    }

    private void awaitState(ServerState state) throws Exception {
        TestWindow.awaitTrue("The server is not " + state, () -> server.process().state() == state);
    }

    /**
     * The request only returns after the answer, so it must not block this thread.
     */
    private boolean requestAndAnswer(String button) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(exit.request());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        TestWindow.answer("Spawnkeeper", texts.get(button));
        return result.get(TestWindow.TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }
}
