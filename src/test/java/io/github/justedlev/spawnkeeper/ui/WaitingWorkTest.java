package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Backups;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.Theme;
import io.github.justedlev.spawnkeeper.mods.catalog.ModCatalog;
import io.github.justedlev.spawnkeeper.mods.catalog.ServerMods;
import io.github.justedlev.spawnkeeper.server.FakeServer;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerBackups;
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
import javafx.scene.control.RadioButton;
import javafx.stage.Stage;
import javafx.stage.Window;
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
import java.time.Clock;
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
        return manager.add(ProfileFactory.create(name, FakeServer.createJar(folder)));
    }

    private <T> T load(String file, String language) throws Exception {
        Texts texts = new Texts(language);
        return TestWindow.onInterface(() -> {
            Themes themes = new Themes(
                    Theme.DARK, new SimpleObjectProperty<>(ColorScheme.DARK), theme -> {
            }
            );
            UiContext context = new UiContext(
                    Configuration.defaults(), manager,
                    new ServerBackups(manager, Clock.systemDefaultZone()), directory, null,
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

    /**
     * Restores from the only backup, which contains the world "old", up to the last question.
     */
    private BackupsController openLastQuestion(Texts texts, boolean overwrite) throws Exception {
        Backups.create(server.profile().directoryPath());
        BackupsController controller = load("backups.fxml", texts.language());
        onInterface(() -> controller.show(server));
        TestWindow.awaitTrue(
                "The backup is not shown", () -> find("backups", ListView.class).getItems().size() == 1
        );
        onInterface(() -> find("backups", ListView.class).getSelectionModel().selectFirst());
        Platform.runLater(controller::restore);
        TestWindow.awaitDialog(texts.get("backups.restore.title"), texts.get("backups.restore"));
        if (overwrite) {
            chooseOverwriting();
            TestWindow.answer(texts.get("backups.restore.title"), texts.get("backups.restore"));
            TestWindow.awaitDialog("Spawnkeeper", texts.get("backups.overwrite"));
        }
        return controller;
    }

    private static void answerLastQuestion(Texts texts, boolean overwrite) throws Exception {
        TestWindow.answer(
                overwrite ? "Spawnkeeper" : texts.get("backups.restore.title"),
                texts.get(overwrite ? "backups.overwrite" : "backups.restore")
        );
    }

    private static void chooseOverwriting() throws Exception {
        onInterface(() -> Window.getWindows().stream()
                .map(window -> window.getScene().getRoot().lookup("#overwriteCurrentWorld"))
                .filter(RadioButton.class::isInstance)
                .map(RadioButton.class::cast)
                .findFirst()
                .orElseThrow()
                .fire());
    }

    private void startAndStop() throws Exception {
        server.start();
        TestWindow.awaitTrue("The server does not run", () -> server.process().state() == ServerState.RUNNING);
        server.process().stop();
        TestWindow.awaitTrue("The server did not stop", () -> !server.process().state().isActive());
    }

    @Test
    void waitingOverwritingRefusesNewerWorld() throws Exception {
        Texts texts = new Texts("en");
        Path level = server.profile().directoryPath().resolve("world/level.dat");
        occupy(Load.FILES);
        openLastQuestion(texts, true);
        answerLastQuestion(texts, true);
        TestWindow.awaitTrue("The restore is not waiting", background::hasWaiting);
        startAndStop();
        Files.writeString(level, "new");
        finish.countDown();
        assertEquals(
                texts.get("error.backup.changed"),
                TestWindow.readAndAnswer(texts.get("error.title"), texts.get("action.close"))
        );
        assertEquals("new", Files.readString(level));
        assertEquals(1, backups());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void waitingRestoreRefusesOtherFolder(boolean overwrite) throws Exception {
        Texts texts = new Texts("en");
        Path other = Files.createDirectories(directory.resolve("Moved").resolve("world")).getParent();
        Files.writeString(other.resolve("world/level.dat"), "other");
        FakeServer.createJar(other);
        occupy(Load.FILES);
        openLastQuestion(texts, overwrite);
        answerLastQuestion(texts, overwrite);
        TestWindow.awaitTrue("The restore is not waiting", background::hasWaiting);
        manager.update(server, server.profile().withPaths(other.toString(), ""));
        finish.countDown();
        assertEquals(
                texts.get("error.backup.changed"),
                TestWindow.readAndAnswer(texts.get("error.title"), texts.get("action.close"))
        );
        assertEquals("other", Files.readString(other.resolve("world/level.dat")));
        assertFalse(Files.exists(other.resolve("backups")));
    }

    /**
     * The user agrees with the answer to the last question, so only what happens after it matters.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoresWorldAsOfLastAnswer(boolean overwrite) throws Exception {
        Texts texts = new Texts("en");
        Path level = server.profile().directoryPath().resolve("world/level.dat");
        occupy(Load.FILES);
        openLastQuestion(texts, overwrite);
        startAndStop();
        Files.writeString(level, "new");
        answerLastQuestion(texts, overwrite);
        TestWindow.awaitTrue("The restore is not waiting", background::hasWaiting);
        finish.countDown();
        String done = texts.get(overwrite ? "backups.overwritten" : "backups.restored");
        TestWindow.awaitTrue("The backup was not restored", () -> find("status", Label.class).getText().equals(done));
        assertEquals("old", Files.readString(level));
        assertEquals(overwrite ? 1 : 2, backups());
    }

    @Test
    void disposedViewDoesNotAskToOverwrite() throws Exception {
        Texts texts = new Texts("en");
        BackupsController controller = openLastQuestion(texts, false);
        TestWindow.answer(texts.get("backups.restore.title"), texts.get("action.cancel"));
        TestWindow.awaitNoDialogs();
        Platform.runLater(() -> {
            controller.restore();
            // Before the name of the world can be reported, because this is still the same step.
            controller.dispose();
        });
        TestWindow.awaitDialog(texts.get("backups.restore.title"), texts.get("backups.restore"));
        chooseOverwriting();
        TestWindow.answer(texts.get("backups.restore.title"), texts.get("backups.restore"));
        TestWindow.awaitNoDialogs();
        // Afterwards, everything that was read is reported on the interface thread.
        workers.shutdown();
        assertTrue(workers.awaitTermination(30, TimeUnit.SECONDS));
        TestWindow.awaitNoDialogs();
        assertEquals("old", Files.readString(server.profile().directoryPath().resolve("world/level.dat")));
    }

    /**
     * Deletions are light work, and only heavy work has a limit.
     */
    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void deletionDoesNotWait(String language) throws Exception {
        Texts texts = new Texts(language);
        BackupsController controller = openLastQuestion(texts, false);
        TestWindow.answer(texts.get("backups.restore.title"), texts.get("action.cancel"));
        occupy(Load.FILES);
        String name = Backups.list(server.profile().directoryPath()).getFirst().file().getFileName().toString();
        Platform.runLater(controller::delete);
        TestWindow.answer("Spawnkeeper", texts.get("action.cancel"));
        TestWindow.awaitNoDialogs();
        assertEquals(1, backups());

        Platform.runLater(controller::delete);
        assertTrue(TestWindow.readAndAnswer("Spawnkeeper", texts.get("backups.delete")).contains(name));
        TestWindow.awaitTrue("The list was not read", () -> find("backups", ListView.class).getItems().isEmpty());
        assertEquals(texts.get("backups.deleted", name), status());
        assertEquals(0, backups());
        assertTrue(TestWindow.onInterface(() -> find("deleteButton", Button.class).isDisabled()));
    }

    @Test
    void lateErrorDoesNotChangeOtherServer() throws Exception {
        Texts texts = new Texts("en");
        Server other = add("Other");
        Backups.create(other.profile().directoryPath());
        Files.delete(server.profile().directoryPath().resolve("world/level.dat"));
        Files.delete(server.profile().directoryPath().resolve("world"));
        occupy(Load.FILES);
        BackupsController controller = load("backups.fxml", "en");
        onInterface(() -> controller.show(server));
        onInterface(controller::create);
        onInterface(() -> controller.show(other));
        TestWindow.awaitTrue(
                "The backup is not shown", () -> find("backups", ListView.class).getItems().size() == 1
        );
        onInterface(() -> find("backups", ListView.class).getSelectionModel().selectFirst());
        finish.countDown();
        assertEquals(
                texts.get("error.backup.no-world"),
                TestWindow.readAndAnswer(texts.get("error.title"), texts.get("action.close"))
        );
        assertEquals("", status());
        assertEquals(1, TestWindow.onInterface(
                () -> find("backups", ListView.class).getSelectionModel().getSelectedItems().size()));
    }

    @Test
    void lateResultDoesNotChangeOtherServer() throws Exception {
        Server other = add("Other");
        occupy(Load.FILES);
        BackupsController controller = load("backups.fxml", "en");
        onInterface(() -> controller.show(server));
        onInterface(controller::create);
        onInterface(() -> controller.show(other));
        finish.countDown();
        TestWindow.awaitTrue("The backup was not made", () -> backups() == 1 && !server.isBusy());
        // Afterwards, the result is reported on the interface thread.
        workers.shutdown();
        assertTrue(workers.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals("", status());
        assertTrue(TestWindow.onInterface(() -> find("backups", ListView.class).getItems().isEmpty()));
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
