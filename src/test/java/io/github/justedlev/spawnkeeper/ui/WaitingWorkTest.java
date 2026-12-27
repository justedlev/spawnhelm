package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Backups;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.model.Theme;
import io.github.justedlev.spawnkeeper.mods.catalog.ModCatalog;
import io.github.justedlev.spawnkeeper.mods.catalog.ServerMods;
import io.github.justedlev.spawnkeeper.server.FakeServer;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import io.github.justedlev.spawnkeeper.server.ServerState;
import io.github.justedlev.spawnkeeper.ui.Background.Load;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tabs of a server while the limits of {@link Background} are used up by other work.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(120)
class WaitingWorkTest {

    @TempDir
    Path directory;

    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Background background = new Background(workers);
    private final CountDownLatch finish = new CountDownLatch(1);
    private ServerManager manager;
    private Server server;
    private Parent root;

    @BeforeEach
    void setUp() throws Exception {
        manager = new ServerManager(AppStorage.inHome(directory.resolve("home")), Configuration.defaults().servers());
        server = add("First");
    }

    @AfterEach
    void tearDown() throws Exception {
        finish.countDown();
        manager.killAll();
        TestWindow.awaitTrue("Work has not ended", () -> !manager.hasUnfinishedWork());
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
    }

    private Server add(String name) throws Exception {
        Path folder = Files.createDirectories(directory.resolve(name).resolve("world")).getParent();
        Files.writeString(folder.resolve("world/level.dat"), "old");
        Eula.setAccepted(folder, true);
        return manager.add(ServerProfile.create(name, FakeServer.createJar(folder)));
    }

    private <T> T load(String file, String language) throws Exception {
        Texts texts = new Texts(language);
        return TestWindow.onInterface(() -> {
            Themes themes = new Themes(
                    Theme.DARK, new SimpleObjectProperty<>(ColorScheme.DARK), theme -> {
            }
            );
            UiContext context = new UiContext(
                    Configuration.defaults(), manager, directory, null,
                    new ServerMods(new ModCatalog(
                            Configuration.defaults().services().modrinth(), Configuration.defaults().stallTimeout()
                    )), background, texts,
                    new Dialogs(new Stage(), texts, themes), address -> {
            }, code -> {
            }, Map.of(), shortcuts -> {
            }, true, wrap -> {
            }, true, show -> {
            }, true, show -> {
            }, themes, null
            );
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/gui/" + file), texts.bundle());
            loader.setControllerFactory(type -> type == BackupsController.class
                    ? new BackupsController(context) : new ModsController(context));
            root = loader.load();
            return loader.getController();
        });
    }

    private void occupy(Load load) throws Exception {
        TestWindow.onInterface(() -> {
            for (int i = 0; i < 2; i++) {
                background.run(
                        load, null, () -> {
                            finish.await();
                            return null;
                        }, result -> {
                        }, error -> {
                        }
                );
            }
            return null;
        });
    }

    private static void onInterface(Runnable action) throws Exception {
        TestWindow.onInterface(() -> {
            action.run();
            return null;
        });
    }

    private <T extends Node> T find(String id, Class<T> type) {
        return type.cast(root.lookup("#" + id));
    }

    private String status() throws Exception {
        return TestWindow.onInterface(() -> find("status", Label.class).getText());
    }

    private int backups() throws Exception {
        return Backups.list(server.profile().directoryPath()).size();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void waitingBackupCanBeCanceled(String language) throws Exception {
        Texts texts = new Texts(language);
        occupy(Load.FILES);
        BackupsController controller = load("backups.fxml", language);
        Server other = add("Other");
        onInterface(() -> controller.show(server));
        assertFalse(TestWindow.onInterface(() -> find("cancelButton", Button.class).isVisible()));
        onInterface(controller::create);
        assertEquals(texts.get("work.waiting"), status());
        assertTrue(TestWindow.onInterface(() -> find("cancelButton", Button.class).isVisible()
                && find("createButton", Button.class).isDisabled()));
        assertFalse(server.isBusy());

        // It belongs to its server, and is still there after another one was shown.
        onInterface(() -> controller.show(other));
        assertEquals("", status());
        onInterface(() -> controller.show(server));
        assertEquals(texts.get("work.waiting"), status());

        onInterface(() -> find("cancelButton", Button.class).fire());
        assertFalse(background.hasWaiting());
        assertEquals("", status());
        assertFalse(TestWindow.onInterface(() -> find("cancelButton", Button.class).isVisible()
                || find("createButton", Button.class).isDisabled()));

        onInterface(controller::create);
        finish.countDown();
        TestWindow.awaitTrue(
                "The backup was not made", () -> find("backups", ListView.class).getItems().size() == 1
        );
        assertEquals(1, backups());
        assertFalse(status().isEmpty() || status().equals(texts.get("work.waiting")));
    }

    /**
     * The user has agreed to replace the world as it was then.
     */
    @Test
    void waitingRestoreRefusesNewerWorld() throws Exception {
        Texts texts = new Texts("en");
        Path level = server.profile().directoryPath().resolve("world/level.dat");
        Backups.create(server.profile().directoryPath());
        BackupsController controller = load("backups.fxml", "en");
        onInterface(() -> controller.show(server));
        TestWindow.awaitTrue(
                "The backup is not shown", () -> find("backups", ListView.class).getItems().size() == 1
        );
        occupy(Load.FILES);
        onInterface(() -> find("backups", ListView.class).getSelectionModel().selectFirst());
        Platform.runLater(controller::restore);
        TestWindow.answer(texts.get("backups.restore.title"), texts.get("backups.restore"));
        TestWindow.awaitTrue("The restore is not waiting", background::hasWaiting);

        server.start();
        TestWindow.awaitTrue("The server does not run", () -> server.process().state() == ServerState.RUNNING);
        server.process().stop();
        TestWindow.awaitTrue("The server did not stop", () -> !server.process().state().isActive());
        Files.writeString(level, "new");
        finish.countDown();
        TestWindow.answer(texts.get("error.title"), texts.get("action.close"));
        assertEquals("new", Files.readString(level));
        assertEquals(1, backups());
    }

    @Test
    void backupOfDisposedViewGoesOn() throws Exception {
        occupy(Load.FILES);
        BackupsController old = load("backups.fxml", "en");
        onInterface(() -> old.show(server));
        onInterface(old::create);
        Parent disposed = root;
        BackupsController current = load("backups.fxml", "ru");
        onInterface(() -> {
            old.dispose();
            current.show(server);
        });
        assertEquals(new Texts("ru").get("work.waiting"), status());
        TestWindow.awaitTrue("The list was not read", () -> find("backups", ListView.class).getItems().isEmpty());
        finish.countDown();
        TestWindow.awaitTrue("The backup was not made", () -> backups() == 1 && !server.isBusy());
        // The new window polls the state, and reads the list again when its tab is opened.
        onInterface(() -> {
            current.refresh();
            current.refreshState();
        });
        assertEquals("", status());
        TestWindow.awaitTrue(
                "The backup is not shown", () -> find("backups", ListView.class).getItems().size() == 1
        );
        assertEquals(0, TestWindow.onInterface(
                () -> ((ListView<?>) disposed.lookup("#backups")).getItems().size()));
        assertEquals(
                new Texts("en").get("work.waiting"),
                TestWindow.onInterface(() -> ((Label) disposed.lookup("#status")).getText())
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void waitingInstallationCanBeCanceled(String language) throws Exception {
        Texts texts = new Texts(language);
        ModsController controller = load("mods.fxml", language);
        occupy(Load.DOWNLOADS);
        onInterface(() -> controller.show(server, false));
        assertFalse(TestWindow.onInterface(() -> root.lookup("#progressRow").isVisible()));
        // As if it had been started before another server was shown.
        TestWindow.onInterface(() -> background.run(
                Load.DOWNLOADS, server, () -> {
                    throw new AssertionError("The work has begun");
                }, result -> {
                }, error -> {
                }
        ));
        onInterface(controller::refreshState);
        assertEquals(texts.get("work.waiting"), status());
        assertTrue(TestWindow.onInterface(() -> root.lookup("#progressRow").isVisible()
                && !root.lookup("#progress").isVisible() && find("reloadButton", Button.class).isDisabled()));
        onInterface(controller::cancel);
        assertFalse(background.hasWaiting());
        assertEquals("", status());
        assertFalse(TestWindow.onInterface(() -> root.lookup("#progressRow").isVisible()));
    }
}
