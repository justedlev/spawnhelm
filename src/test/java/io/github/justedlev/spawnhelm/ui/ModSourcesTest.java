package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.mods.catalog.ModProject;
import io.github.justedlev.spawnhelm.mods.catalog.TestSources;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.Workers;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Labeled;
import javafx.scene.control.ListView;
import javafx.scene.control.TextInputControl;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Chooses the sources of mods, and uses several of them in the tab with the mods.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(120)
class ModSourcesTest {

    @TempDir
    Path directory;

    private final Workers workers = new Workers();
    private final List<String> opened = new CopyOnWriteArrayList<>();
    private TestSources sources;
    private Server server;
    private ModsController controller;
    private Stage stage;

    @BeforeEach
    void setUp() throws Exception {
        sources = new TestSources(directory);
        Path launcher = TestSources.server(Files.createDirectory(directory.resolve("server")));
        server = new ServerManager(AppStorage.inHome(directory.resolve("home")), Configuration.defaults().servers())
                .add(ServerProfile.create("First", launcher));
    }

    @AfterEach
    void tearDown() throws Exception {
        TestWindow.onInterface(() -> {
            if (controller != null) {
                controller.dispose();
            }
            // Includes the dialogs of a test that has failed.
            List.copyOf(Window.getWindows()).forEach(Window::hide);
            return null;
        });
        workers.shutdownNow();
        sources.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void savesSourcesAndKey(String language) throws Exception {
        Texts texts = new Texts(language);
        Path home = directory.resolve("user");
        AppStorage storage = AppStorage.inHome(home);
        storage.saveSettings(storage.loadSettings().withLanguage(language).withCheckReleases(false));
        String title = texts.get("sources.title");
        String save = texts.get("action.save");
        try (TestWindow window = TestWindow.open(home)) {
            window.fireMenuItem("modSources");
            TestWindow.awaitDialog(title, save);
            assertTrue(isSelected("modSourceMODRINTH"));
            assertFalse(isSelected("modSourceCURSEFORGE"));
            assertFalse(isSaveDisabled());

            fire("modSourceCURSEFORGE");
            assertTrue(isSaveDisabled());
            assertEquals(texts.get("sources.key.missing"), text("modSourceProblem"));
            type("two words");
            assertTrue(isSaveDisabled());
            assertEquals(texts.get("sources.key.invalid"), text("modSourceProblem"));
            type(" my-key\n");
            assertFalse(isSaveDisabled());
            TestWindow.answer(title, save);
            TestWindow.awaitTrue(
                    "The sources were not saved",
                    () -> storage.loadSettings().modSources().equals(List.of(ModSource.values()))
            );
            assertEquals(Optional.of("my-key"), storage.curseForgeKey().load());
        }

        // The data of the first window stays reserved until the process ends.
        Path next = directory.resolve("next");
        AppStorage copy = AppStorage.inHome(next);
        copy.saveSettings(storage.loadSettings());
        copy.curseForgeKey().save("my-key");
        try (TestWindow window = TestWindow.open(next)) {
            window.fireMenuItem("modSources");
            TestWindow.awaitDialog(title, save);
            assertTrue(isSelected("modSourceCURSEFORGE"));
            // The key is never shown again.
            assertEquals("", field().getText());
            assertEquals(texts.get("sources.key.saved"), field().getPromptText());
            fire("removeModSourceKey");
            assertTrue(isSaveDisabled());
            fire("modSourceCURSEFORGE");
            TestWindow.answer(title, save);
            TestWindow.awaitTrue(
                    "The sources were not saved",
                    () -> copy.loadSettings().modSources().equals(List.of(ModSource.MODRINTH))
            );
            assertEquals(Optional.empty(), copy.curseForgeKey().load());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void searchesInChosenSources(String language) throws Exception {
        Texts texts = new Texts(language);
        open(texts);
        awaitLabel(texts.get("catalog.hint", "Modrinth, CurseForge"));
        awaitLabel("f101  \u00b7  " + texts.get("catalog.client.UNKNOWN") + "  \u00b7  CurseForge");

        Platform.runLater(controller::add);
        String title = texts.get("catalog.add");
        TestWindow.awaitDialog(title, texts.get("catalog.search.choose"));
        awaitResults("Mod A", "Mod 10");
        awaitLabel(texts.get("catalog.search.by", "A", 5) + "  \u00b7  Modrinth");
        awaitLabel(texts.get("catalog.search.by", "B", 7) + "  \u00b7  CurseForge");
        choose(Set.of(ModSource.CURSEFORGE));
        awaitResults("Mod 10");

        sources.failCurseForge();
        choose(Set.of(ModSource.values()));
        awaitResults("Mod A");
        awaitLabel(texts.get(
                "catalog.source-failed",
                "CurseForge",
                texts.get("error.unexpected", "IOException: HTTP 500: 127.0.0.1")
        ));
        TestWindow.answer(title, texts.get("action.cancel"));
        TestWindow.awaitNoDialog(title);
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void opensPageOfModThatCannotBeDownloaded(String language) throws Exception {
        Texts texts = new Texts(language);
        Files.delete(directory.resolve("server/mods/installed.jar"));
        open(texts);
        awaitLabel(texts.get("catalog.hint", "Modrinth, CurseForge"));
        TestWindow.awaitTrue("The mods were not loaded", () -> !isDisabled("addButton"));
        Platform.runLater(controller::add);
        TestWindow.awaitDialog(texts.get("catalog.add"), texts.get("catalog.search.choose"));
        awaitResults("Mod A", "Mod 10");
        TestWindow.onInterface(() -> {
            results().getSelectionModel().select(1);
            return null;
        });
        TestWindow.answer(texts.get("catalog.add"), texts.get("catalog.search.choose"));
        TestWindow.answerMessage(
                texts.get("error.catalog.page-only", "Mod 10", "CurseForge"),
                texts.get("catalog.page.open")
        );
        TestWindow.awaitTrue(
                "The page was not opened",
                () -> opened.equals(List.of("https://www.curseforge.com/projects/10"))
        );
    }

    @Test
    void looksAsBeforeWithOneSource() throws Exception {
        Texts texts = new Texts("en");
        sources.use(ModSource.MODRINTH);
        open(texts);
        awaitLabel(texts.get("catalog.unknown", "Modrinth", "installed.jar"));
        Platform.runLater(controller::add);
        TestWindow.awaitDialog(texts.get("catalog.add"), texts.get("catalog.search.choose"));
        awaitResults("Mod A");
        awaitLabel(texts.get("catalog.search.by", "A", 5));
        assertEquals(0, TestWindow.onInterface(() -> nodes("modSource").count()));
        TestWindow.answer(texts.get("catalog.add"), texts.get("action.cancel"));
    }

    @Test
    void explainsThatAllSourcesAreOff() throws Exception {
        Texts texts = new Texts("en");
        sources.use();
        open(texts);
        awaitLabel(texts.get("catalog.hint.off"));
        awaitLabel(texts.get("catalog.unchecked", "installed.jar"));
        assertTrue(isDisabled("addButton"));
    }

    private void open(Texts texts) throws Exception {
        TestWindow.onInterface(() -> {
            stage = new Stage();
            Themes themes = new Themes(
                    Theme.DARK,
                    new SimpleObjectProperty<>(ColorScheme.DARK),
                    theme -> {
                    }
            );
            Configuration defaults = Configuration.defaults();
            UiContext context = new UiContext(
                    defaults.downloads(),
                    defaults.servers(),
                    defaults.folderTimeout(),
                    null,
                    null,
                    directory,
                    null,
                    sources.mods(),
                    sources.sources(),
                    chosen -> true,
                    new Background(workers),
                    texts,
                    new Dialogs(stage, texts, themes),
                    opened::add,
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
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/gui/mods.fxml"), texts.bundle());
            loader.setControllerFactory(type -> new ModsController(context));
            Parent root = loader.load();
            controller = loader.getController();
            stage.setScene(new Scene(root, 900, 600));
            stage.show();
            controller.show(server, true);
            return null;
        });
    }

    private static Stream<Node> nodes(String id) {
        return all().filter(node -> id.equals(node.getId()));
    }

    private static Stream<Node> all() {
        return List.copyOf(Window.getWindows()).stream()
                .flatMap(window -> window.getScene().getRoot().lookupAll("*").stream());
    }

    private static <T extends Node> T find(String id, Class<T> type) {
        return nodes(id).filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private static boolean isSelected(String id) throws Exception {
        return TestWindow.onInterface(() -> find(id, CheckBox.class).isSelected());
    }

    private static boolean isDisabled(String id) throws Exception {
        return TestWindow.onInterface(() -> find(id, Node.class).isDisabled());
    }

    private static void fire(String id) throws Exception {
        TestWindow.onInterface(() -> {
            find(id, ButtonBase.class).fire();
            return null;
        });
    }

    private static TextInputControl field() throws Exception {
        return TestWindow.onInterface(() -> find("modSourceKey", TextInputControl.class));
    }

    private static void type(String text) throws Exception {
        TestWindow.onInterface(() -> {
            find("modSourceKey", TextInputControl.class).setText(text);
            return null;
        });
    }

    private static String text(String id) throws Exception {
        return TestWindow.onInterface(() -> find(id, Labeled.class).getText());
    }

    private static boolean isSaveDisabled() throws Exception {
        return TestWindow.onInterface(() -> {
            DialogPane pane = (DialogPane) find("modSourceKey", Node.class).getScene().getRoot();
            return pane.lookupButton(pane.getButtonTypes().getFirst()).isDisabled();
        });
    }

    @SuppressWarnings("unchecked")
    private static ListView<ModProject> results() {
        return find("modResults", ListView.class);
    }

    private static void awaitResults(String... titles) throws Exception {
        TestWindow.awaitTrue(
                "Other mods were found",
                () -> results().getItems().stream().map(ModProject::title).toList().equals(List.of(titles))
        );
    }

    @SuppressWarnings("unchecked")
    private static void choose(Set<ModSource> chosen) throws Exception {
        TestWindow.onInterface(() -> {
            ((ComboBox<Set<ModSource>>) find("modSource", ComboBox.class)).setValue(chosen);
            return null;
        });
    }

    private static void awaitLabel(String text) throws Exception {
        TestWindow.awaitTrue(
                "There is no text \"" + text + "\"",
                () -> all().filter(Labeled.class::isInstance)
                        .map(node -> ((Labeled) node).getText())
                        .anyMatch(text::equals)
        );
    }
}
