package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.justedlev.spawnhelm.server.WorldBackup;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
        server = manager.add(ServerProfile.create("First", jar));
        exit = TestWindow.onInterface(() ->
                new ExitSteps(
                        manager,
                        new Dialogs(
                                new Stage(),
                                texts,
                                new Themes(
                                        Theme.DARK,
                                        new SimpleObjectProperty<>(ColorScheme.DARK),
                                        theme -> {
                                        }
                                )
                        ),
                        texts,
                        ends::incrementAndGet
                ));
    }

    @AfterEach
    void stopServer() throws Exception {
        server.process().kill();
        awaitState(ServerState.STOPPED);
    }

    @Test
    void endsAtOnceIfNothingIsRunning() throws Exception {
        assertFalse(TestWindow.onInterface(exit::request));
        assertEquals(1, ends.get());
        assertFalse(exit.accepted());
    }

    @Test
    void keepsRunningIfCanceled() throws Exception {
        startServer();
        assertFalse(requestAndAnswer("action.cancel"));
        assertFalse(exit.accepted());
        assertEquals(ServerState.RUNNING, server.process().state());
        assertEquals(0, ends.get());
    }

    @Test
    void endsOnlyAfterServersHaveStopped() throws Exception {
        startServer();
        assertTrue(requestAndAnswer("exit.stop"));
        assertTrue(exit.accepted());
        assertEquals(0, ends.get());
        // Otherwise, a server could start while the others stop.
        assertEquals("error.closing", assertThrows(UserException.class, () -> WorldBackup.create(server)).key());

        TestWindow.awaitTrue(
                "The application did not end",
                () -> {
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
        TestWindow.answer("Spawnhelm", texts.get(button));
        return result.get(TestWindow.TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }
}
