package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.Backups;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.mods.catalog.ModCatalog;
import io.github.justedlev.spawnhelm.mods.catalog.ModSources;
import io.github.justedlev.spawnhelm.mods.catalog.ServerMods;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerBackups;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.justedlev.spawnhelm.server.Workers;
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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The tabs of a server while other work has taken all places for heavy work.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(120)
class WaitingWorkTest {

    @TempDir
    Path directory;

    private final Workers workers = new Workers(Workers.LIGHT, new Workers.Limits(1, 10));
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
        assertTrue(workers.awaitTermination(Duration.ofSeconds(10)));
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
                    Theme.DARK,
                    new SimpleObjectProperty<>(ColorScheme.DARK),
                    theme -> {
                    }
            );
            Configuration defaults = Configuration.defaults();
            ModSources sources = new ModSources(AppStorage.inHome(directory).curseForgeKey());
            UiContext context = new UiContext(
                    defaults.downloads(),
                    defaults.servers(),
                    defaults.folderTimeout(),
                    manager,
                    new ServerBackups(manager, Clock.systemDefaultZone()),
                    directory,
                    null,
                    new ServerMods(new ModCatalog(defaults.downloads(), sources)),
                    sources,
                    chosen -> true,
                    background,
                    texts,
                    new Dialogs(new Stage(), texts, themes),
                    address -> {
                    },
                    code -> {
                    },
                    Map.of(),
                    shortcuts -> {
                    },
                    true,
                    wrap -> {
                    },
                    true,
                    show -> {
                    },
                    true,
                    show -> {
                    },
                    themes,
                    null,
                    null,
                    false
            );
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/gui/" + file), texts.bundle());
            loader.setControllerFactory(type -> type == BackupsController.class
                    ? new BackupsController(context) : new ModsController(context));
            root = loader.load();
            return loader.getController();
        });
    }

    /**
     * Takes the only place for heavy work until the test lets it finish.
     */
    private void occupy() throws Exception {
        CountDownLatch begun = new CountDownLatch(1);
        onInterface(() -> background.runHeavy(
                () -> {
                    begun.countDown();
                    finish.await();
                    return null;
                },
                waiting -> {
                },
                result -> {
                },
                error -> {
                },
                () -> {
                }
        ));
        begun.await();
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

    private int shownBackups() {
        return find("backups", ListView.class).getItems().size();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void backupTellsThatItWaits(String language) throws Exception {
        Texts texts = new Texts(language);
        occupy();
        BackupsController controller = load("backups.fxml", language);
        Server other = add("Other");
        onInterface(() -> controller.show(server));
        onInterface(controller::create);
        assertEquals(texts.get("work.waiting"), status());
        assertTrue(TestWindow.onInterface(() -> find("createButton", Button.class).isDisabled()));
        assertFalse(server.isBusy());

        // It belongs to its server, and is still there after another one was shown.
        onInterface(() -> controller.show(other));
        assertEquals("", status());
        assertFalse(TestWindow.onInterface(() -> find("createButton", Button.class).isDisabled()));
        onInterface(() -> controller.show(server));
        assertEquals(texts.get("work.waiting"), status());
        assertTrue(TestWindow.onInterface(() -> find("createButton", Button.class).isDisabled()));

        finish.countDown();
        TestWindow.awaitTrue("The backup was not made", () -> shownBackups() == 1);
        Path file = Backups.list(server.profile().directoryPath()).getFirst().file();
        assertEquals(texts.get("backups.done", file.getFileName()), status());
        assertFalse(TestWindow.onInterface(() -> find("createButton", Button.class).isDisabled()));
    }

    /**
     * The user has agreed to replace the world as it was then.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void waitingRestoreRefusesNewerWorld(boolean overwrite) throws Exception {
        Texts texts = new Texts("en");
        Path level = server.profile().directoryPath().resolve("world/level.dat");
        Backups.create(server.profile().directoryPath());
        BackupsController controller = load("backups.fxml", "en");
        onInterface(() -> controller.show(server));
        TestWindow.awaitTrue("The backup is not shown", () -> shownBackups() == 1);
        occupy();
        onInterface(() -> find("backups", ListView.class).getSelectionModel().selectFirst());
        Platform.runLater(controller::restore);
        TestWindow.awaitDialog(texts.get("backups.restore.title"), texts.get("backups.restore"));
        if (overwrite) {
            onInterface(WaitingWorkTest::chooseOverwriting);
        }
        TestWindow.answer(texts.get("backups.restore.title"), texts.get("backups.restore"));
        if (overwrite) {
            TestWindow.answer("Spawnhelm", texts.get("backups.overwrite"));
        }
        TestWindow.awaitTrue(
                "The restore is not waiting",
                () -> find("status", Label.class).getText().equals(texts.get("work.waiting"))
        );

        server.start();
        TestWindow.awaitTrue("The server does not run", () -> server.process().state() == ServerState.RUNNING);
        server.process().stop();
        TestWindow.awaitTrue("The server did not stop", () -> !server.process().state().isActive());
        Files.writeString(level, "new");
        finish.countDown();
        TestWindow.answer(texts.get("error.title"), texts.get("action.close"));
        assertEquals("new", Files.readString(level));
        assertEquals(1, Backups.list(server.profile().directoryPath()).size());
    }

    private static void chooseOverwriting() {
        List.copyOf(Window.getWindows()).stream()
                .map(window -> window.getScene().getRoot().lookup("#overwriteCurrentWorld"))
                .filter(RadioButton.class::isInstance)
                .map(RadioButton.class::cast)
                .forEach(RadioButton::fire);
    }

    @Test
    void backupOfDisposedViewGoesOn() throws Exception {
        occupy();
        BackupsController old = load("backups.fxml", "en");
        onInterface(() -> old.show(server));
        onInterface(old::create);
        onInterface(old::dispose);
        finish.countDown();
        TestWindow.awaitTrue(
                "The backup was not made",
                () -> Backups.list(server.profile().directoryPath()).size() == 1 && !server.isBusy()
        );
        onInterface(old::refreshState);
        assertEquals(new Texts("en").get("work.waiting"), status());
        assertEquals(0, TestWindow.onInterface(this::shownBackups));
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void waitingChangeOfModsCanBeCanceled(String language) throws Exception {
        Texts texts = new Texts(language);
        occupy();
        ModsController controller = load("mods.fxml", language);
        onInterface(() -> controller.show(server, false));
        onInterface(() -> controller.change(
                "catalog.installing",
                () -> fail("Must not run"),
                result -> fail("Must not succeed")
        ));
        assertEquals(texts.get("work.waiting"), status());
        assertTrue(TestWindow.onInterface(() -> root.lookup("#progressRow").isVisible()));
        onInterface(controller::cancel);
        assertEquals("", status());
        assertFalse(TestWindow.onInterface(() -> root.lookup("#progressRow").isVisible()));
    }

    /**
     * The change can still succeed if it does not notice the cancellation in time.
     */
    @Test
    void canceledChangeOfModsIsNoSuccess() throws Exception {
        ModsController controller = load("mods.fxml", "en");
        onInterface(() -> controller.show(server, false));
        AtomicBoolean succeeded = new AtomicBoolean();
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        onInterface(() -> controller.change(
                "catalog.installing",
                () -> {
                    begun.countDown();
                    try {
                        finish.await();
                    } catch (InterruptedException e) {
                        // Too late to undo anything.
                    }
                    ended.countDown();
                    return "done";
                },
                result -> succeeded.set(true)
        ));
        begun.await();
        assertEquals(new Texts("en").get("catalog.installing"), status());
        onInterface(controller::cancel);
        ended.await();
        // Only begins after the canceled change has ended, and reports after it.
        CountDownLatch reported = new CountDownLatch(1);
        onInterface(() -> background.runHeavy(
                () -> null,
                waiting -> {
                },
                result -> reported.countDown(),
                error -> {
                },
                () -> {
                }
        ));
        reported.await();
        assertFalse(succeeded.get());
    }
}
