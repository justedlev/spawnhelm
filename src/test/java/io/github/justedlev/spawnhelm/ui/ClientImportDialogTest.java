package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.download.FakeInstaller;
import io.github.justedlev.spawnhelm.download.FakeInstaller.Behavior;
import io.github.justedlev.spawnhelm.download.FakeService;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.download.VersionCatalog;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.PropertiesFile;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.mods.local.TestMods;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.Workers;
import io.github.justedlev.spawnhelm.worlds.TestWorlds;
import io.github.palexdev.materialfx.controls.MFXTextField;
import io.github.palexdev.materialfx.controls.MFXToggleButton;
import javafx.application.ColorScheme;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Creates servers from small clients in the dialog, with a local web server and an imitation of the installer.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(180)
class ClientImportDialogTest {

    private static final String BOTH = "\"environment\": \"*\"";

    @TempDir
    Path temporary;

    private Path client;
    private FakeService service;
    private ServerManager manager;
    private ClientImportDialog dialog;

    @BeforeEach
    void setUp() throws Exception {
        client = Files.createDirectory(temporary.resolve("My client"));
        manager = new ServerManager(AppStorage.inHome(temporary.resolve("home")), Configuration.defaults().servers());
        service = new FakeService();
        service.serve(
                "/manifest",
                "{'versions':[{'id':'1.21.4','type':'release','url':'B/minecraft'},"
                        + "{'id':'24w45a','type':'snapshot','url':'B/minecraft'},"
                        + "{'id':'1.21.1','type':'release','url':'B/minecraft'},"
                        + "{'id':'1.20.1','type':'release','url':'B/minecraft'}]}"
        );
        byte[] server = "minecraft content".getBytes(StandardCharsets.UTF_8);
        service.serve(
                "/minecraft",
                "{'javaVersion':{'majorVersion':21},'downloads':{'server':{'url':'B/server.jar','sha1':'"
                        + hash("SHA-1", server) + "'}}}"
        );
        service.serve("/server.jar", server);
    }

    private static String hash(String algorithm, byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(content));
    }

    private void serveQuilt(Behavior behavior) throws Exception {
        byte[] installer = FakeInstaller.jar(behavior, FakeInstaller.QUILT);
        service.serve(
                "/v3/versions/game",
                "[{'version':'1.21.4','stable':true},{'version':'1.21.1','stable':true},"
                        + "{'version':'1.20.1','stable':true}]"
        );
        service.serve(
                "/v3/versions/installer",
                "[{'version':'0.15.1','url':'B/quilt.jar','hashes':{'sha256':'"
                        + hash("SHA-256", installer) + "'}}]"
        );
        service.serve("/quilt.jar", installer);
        // The newest one first.
        service.serve(
                "/v3/versions/loader",
                "[{'version':'0.31.0'},{'version':'0.30.2'},{'version':'0.30.0-beta.1'},{'version':'0.29.0'}]"
        );
        for (String minecraft : List.of("1.21.4", "1.21.1", "1.20.1")) {
            service.serve(
                    "/v3/versions/loader/" + minecraft,
                    "[{'loader':{'version':'0.29.0'}},{'loader':{'version':'0.30.0-beta.1'}},"
                            + "{'loader':{'version':'0.30.2'}},{'loader':{'version':'0.31.0'}}]"
            );
            for (String loader : List.of("0.31.0", "0.30.2", "0.30.0-beta.1", "0.29.0")) {
                service.serve("/v3/versions/loader/" + minecraft + "/" + loader, "{}");
            }
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        TestWindow.onInterface(() -> {
            if (dialog != null) {
                dialog.close();
            }
            return null;
        });
        service.close();
    }

    private void writeQuiltLog(String minecraft) throws Exception {
        writeQuiltLog(minecraft, "0.30.2");
    }

    private void writeQuiltLog(String minecraft, String loader) throws Exception {
        TestMods.write(
                client.resolve("logs/latest.log"),
                "[12:00:00] [main/INFO]: Loading Minecraft " + minecraft + " with Quilt Loader " + loader + "\n"
        );
    }

    private void open(Texts texts) throws Exception {
        Configuration defaults = Configuration.defaults();
        DownloadSettings downloads = new DownloadSettings(
                service.uri().resolve("manifest"),
                service.uri(),
                service.uri(),
                service.uri(),
                service.uri(),
                service.uri(),
                service.uri().resolve("promotions"),
                service.uri(),
                service.uri(),
                service.uri(),
                Duration.ofSeconds(30),
                defaults.downloads().releaseCheckTimeout()
        );
        TestWindow.onInterface(() -> {
            Themes themes = new Themes(
                    Theme.DARK,
                    new SimpleObjectProperty<>(ColorScheme.DARK),
                    theme -> {
                    }
            );
            dialog = new ClientImportDialog(new UiContext(
                    downloads,
                    defaults.servers(),
                    defaults.folderTimeout(),
                    manager,
                    null,
                    temporary.resolve("servers"),
                    new VersionCatalog(downloads),
                    null,
                    null,
                    null,
                    new Background(new Workers()),
                    texts,
                    new Dialogs(null, texts, themes),
                    address -> {
                    },
                    language -> {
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
            ));
            dialog.show();
            dialog.useClient(client);
            return null;
        });
    }

    private <T extends Node> T find(String id, Class<T> type) {
        return type.cast(dialog.getDialogPane().lookup("#" + id));
    }

    private Button button(ButtonBar.ButtonData data) {
        return dialog.getDialogPane().getButtonTypes().stream()
                .filter(type -> type.getButtonData() == data)
                .map(type -> (Button) dialog.getDialogPane().lookupButton(type))
                .findFirst()
                .orElseThrow();
    }

    private void press(ButtonBar.ButtonData data) throws Exception {
        TestWindow.onInterface(() -> {
            button(data).fire();
            return null;
        });
    }

    private void awaitVersion(String id) throws Exception {
        TestWindow.awaitTrue(
                "The version is not " + id,
                () -> find("clientVersion", ComboBox.class).getValue()
                        instanceof Version version && version.id().equals(id)
        );
        TestWindow.awaitTrue(
                "The builds were not loaded",
                () -> !build().isVisible() || build().getValue() != null
        );
    }

    private void awaitStatus(String text) throws Exception {
        TestWindow.awaitTrue(
                "The status is not " + text,
                () -> find("transferStatus", Label.class).getText().equals(text)
        );
    }

    private List<String> versions() throws Exception {
        return TestWindow.onInterface(() -> ((ComboBox<?>) find("clientVersion", ComboBox.class)).getItems().stream()
                .map(item -> ((Version) item).id())
                .toList());
    }

    private List<String> notices() throws Exception {
        return TestWindow.onInterface(() -> find("clientNotices", VBox.class).getChildren().stream()
                .map(node -> ((Label) node).getText())
                .toList());
    }

    private void select(String id, int index) throws Exception {
        TestWindow.onInterface(() -> {
            find(id, ComboBox.class).getSelectionModel().select(index);
            return null;
        });
    }

    private Object type() throws Exception {
        return TestWindow.onInterface(() -> find("clientType", ComboBox.class).getValue());
    }

    private boolean isPossible() throws Exception {
        return !TestWindow.onInterface(() -> button(ButtonBar.ButtonData.OK_DONE).isDisabled());
    }

    private String modNames() throws Exception {
        return TestWindow.onInterface(() -> find("clientModNames", Label.class).getText());
    }

    private Path created() throws Exception {
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        assertEquals(List.of(dialog.getResult().server()), manager.servers());
        return dialog.getResult().server().profile().directoryPath();
    }

    /**
     * The loader, the version, the mods, and the last played world are chosen without the user.
     */
    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void createsServerThatFitsTheClient(String language) throws Exception {
        Texts texts = new Texts(language);
        writeQuiltLog("1.21.1");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        TestMods.fabric(client.resolve("mods"), "unclear", "");
        TestMods.fabric(client.resolve("mods"), "client", "\"environment\": \"client\"");
        Map<String, Object> level = TestWorlds.level("My world", "1.21.1");
        level.put("ServerBrands", List.of("quilt"));
        level.put("Player", Map.of("Health", 20f));
        TestWorlds.write(client.resolve("saves/World"), level);
        TestWorlds.makeOld(client);
        Map<Path, TestWorlds.FileState> before = TestWorlds.state(client);
        serveQuilt(Behavior.SUCCEED);

        open(texts);
        awaitVersion("1.21.1");
        assertEquals(ServerType.QUILT, type());
        assertEquals(List.of("1.21.4", "1.21.1"), versions());
        assertEquals(List.of(texts.get("client.notice.owner.LOST")), notices());
        assertEquals(
                texts.get("client.mods.needed", 1, "both mod") + "\n" + texts.get("client.mods.undecided", 1),
                modNames()
        );
        assertEquals("My world", TestWindow.onInterface(() -> find("clientName", MFXTextField.class).getText()));

        press(ButtonBar.ButtonData.OK_DONE);
        Path folder = created();
        assertEquals(temporary.resolve("servers/My world"), folder);
        assertEquals(client, dialog.getResult().undecided());
        assertEquals("world", PropertiesFile.read(folder.resolve("server.properties")).get("level-name"));
        assertEquals("blocks", Files.readString(folder.resolve("world/region/r.0.0.mca")));
        assertTrue(Files.exists(folder.resolve("mods/both.jar")));
        assertFalse(Files.exists(folder.resolve("mods/unclear.jar")));
        assertFalse(Files.exists(folder.resolve("mods/client.jar")));
        assertEquals(before, TestWorlds.state(client));
    }

    @Test
    void createsServerWithoutWorldAndMods() throws Exception {
        Texts texts = new Texts("en");
        writeQuiltLog("1.20.1");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        TestMods.fabric(client.resolve("mods"), "unclear", "");
        serveQuilt(Behavior.SUCCEED);
        open(texts);
        awaitVersion("1.20.1");
        assertEquals(List.of(), notices());
        assertEquals("My client", TestWindow.onInterface(() -> find("clientName", MFXTextField.class).getText()));

        select("clientType", 0);
        awaitVersion("1.20.1");
        assertEquals(texts.get("client.mods.no-loader"), modNames());
        assertFalse(TestWindow.onInterface(() -> find("clientMods", Node.class).isVisible()));
        press(ButtonBar.ButtonData.OK_DONE);
        Path folder = created();
        assertNull(dialog.getResult().undecided());
        assertFalse(Files.exists(folder.resolve("mods")));
        assertFalse(Files.exists(folder.resolve("world")));
    }

    @Test
    void copiesNoModsIfTheUserRefuses() throws Exception {
        writeQuiltLog("1.21.1");
        TestMods.fabric(client.resolve("mods"), "both", BOTH + ", \"depends\": {\"nowhere\": \"*\"}");
        TestMods.fabric(client.resolve("mods"), "unclear", "");
        serveQuilt(Behavior.SUCCEED);
        Texts texts = new Texts("en");
        open(texts);
        awaitVersion("1.21.1");
        assertEquals(List.of(texts.get("mods.missing", "nowhere (both mod)")), notices());
        select("clientVersion", 0);
        awaitVersion("1.21.4");
        assertEquals(
                List.of(
                        texts.get("mods.missing", "nowhere (both mod)"),
                        texts.get("mods.warning.version.different", "1.21.1", "1.21.4")
                ),
                notices()
        );
        TestWindow.onInterface(() -> {
            find("clientMods", MFXToggleButton.class).setSelected(false);
            return null;
        });
        assertEquals(List.of(), notices());
        // The only version that the imitation of the installer knows.
        select("clientVersion", 1);
        awaitVersion("1.21.1");
        press(ButtonBar.ButtonData.OK_DONE);
        assertFalse(Files.exists(created().resolve("mods")));
        assertNull(dialog.getResult().undecided());
    }

    /**
     * The client has been updated since the world was played, and its mods with it.
     */
    @Test
    void prefersVersionOfModsOverTheOneOfTheWorld() throws Exception {
        Texts texts = new Texts("en");
        writeQuiltLog("1.21.4");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        Map<String, Object> level = TestWorlds.level("A", "1.20.1");
        level.put("ServerBrands", List.of("quilt"));
        TestWorlds.write(client.resolve("saves/World"), level);
        serveQuilt(Behavior.SUCCEED);
        open(texts);
        awaitVersion("1.21.4");
        assertEquals(List.of(texts.get("client.notice.upgrade", "1.20.1", "1.21.4")), notices());
        // Vanilla ignores the mods, so nothing speaks for an upgrade.
        select("clientType", 0);
        awaitVersion("1.20.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void neverOffersOlderVersion(String language) throws Exception {
        Texts texts = new Texts(language);
        Map<String, Object> newest = TestWorlds.level("Snapshot", "24w45a");
        newest.put("LastPlayed", 1_800_000_000_000L);
        TestWorlds.write(client.resolve("saves/a"), newest);
        TestWorlds.write(client.resolve("saves/b"), TestWorlds.level("Between", "1.21.3"));
        TestWorlds.write(client.resolve("saves/c"), TestWorlds.level("Newer", "1.22"));
        TestWorlds.write(client.resolve("saves/d"), Map.of("LevelName", "Unknown"));
        TestWorlds.write(client.resolve("saves/e"), Map.of());
        Files.writeString(client.resolve("saves/e/level.dat"), "damaged");
        String damaged = texts.get("client.damaged", "e");

        open(texts);
        awaitVersion("24w45a");
        assertEquals(List.of("1.21.4", "24w45a"), versions());
        assertEquals(List.of(damaged), notices());

        select("clientWorld", 2);
        awaitVersion("1.21.4");
        assertEquals(List.of("1.21.4"), versions());
        assertEquals(List.of(texts.get("client.notice.upgrade", "1.21.3", "1.21.4"), damaged), notices());
        assertTrue(isPossible());

        select("clientWorld", 3);
        assertEquals(List.of(), versions());
        assertEquals(List.of(texts.get("client.notice.none", "1.22"), damaged), notices());
        assertFalse(isPossible());

        // Nothing is guessed: the user has to choose.
        select("clientWorld", 4);
        assertEquals(List.of("1.21.4", "1.21.1", "1.20.1"), versions());
        assertEquals(List.of(texts.get("client.notice.unknown"), damaged), notices());
        assertFalse(isPossible());
        select("clientVersion", 1);
        assertTrue(isPossible());

        select("clientWorld", 0);
        awaitVersion("1.21.4");
        assertEquals(List.of("1.21.4", "1.21.1", "1.20.1"), versions());
        assertTrue(isPossible());
    }

    @Test
    void explainsWrongFolder() throws Exception {
        Texts texts = new Texts("en");
        open(texts);
        awaitStatus(texts.get("error.client.folder", client));
        assertFalse(isPossible());
        TestWorlds.write(client.resolve("saves/World"), TestWorlds.level("A", "1.21.4"));
        TestWindow.onInterface(() -> {
            dialog.useClient(client);
            return null;
        });
        awaitVersion("1.21.4");
        awaitStatus("");
    }

    @Test
    void repeatsFailedLoading() throws Exception {
        Texts texts = new Texts("en");
        TestWorlds.write(client.resolve("saves/World"), TestWorlds.level("A", "1.21.4"));
        service.serve("/manifest", "no json");
        open(texts);
        TestWindow.awaitTrue("The error is not shown", this::isPossibleWithoutVersion);
        service.serve("/manifest", "{'versions':[{'id':'1.21.4','type':'release','url':'B/minecraft'}]}");
        press(ButtonBar.ButtonData.OK_DONE);
        awaitVersion("1.21.4");
        awaitStatus("");
    }

    private boolean isPossibleWithoutVersion() {
        return !button(ButtonBar.ButtonData.OK_DONE).isDisabled()
                && find("clientVersion", ComboBox.class).getValue() == null
                && !find("transferStatus", Label.class).getText().isEmpty();
    }

    /**
     * An installer does not report any progress, so only an interruption can stop it.
     */
    @Test
    void cancelsInstallation() throws Exception {
        writeQuiltLog("1.21.1");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        serveQuilt(Behavior.WAIT);
        open(new Texts("en"));
        awaitVersion("1.21.1");
        press(ButtonBar.ButtonData.OK_DONE);
        Path folder = temporary.resolve("servers/My client");
        TestWindow.awaitTrue("The installer did not start", () -> Files.exists(folder.resolve("waiting")));
        press(ButtonBar.ButtonData.CANCEL_CLOSE);
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        assertNull(dialog.getResult());
        assertEquals(List.of(), manager.servers());
        assertFalse(Files.exists(temporary.resolve("servers")));
    }

    @SuppressWarnings("unchecked")
    private ComboBox<Build> build() {
        return (ComboBox<Build>) dialog.getDialogPane().lookup("#build");
    }

    private String chosenBuild() throws Exception {
        return TestWindow.onInterface(() -> build().getValue() == null ? null : build().getValue().id());
    }

    private List<String> builds() throws Exception {
        return TestWindow.onInterface(() -> build().getItems().stream()
                .map(item -> build().getConverter().toString(item))
                .toList());
    }

    private void openWithLoader(Texts texts, String loader) throws Exception {
        writeQuiltLog("1.21.1", loader);
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        serveQuilt(Behavior.SUCCEED);
        open(texts);
        awaitVersion("1.21.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void installsLoaderOfTheClient(String language) throws Exception {
        Texts texts = new Texts(language);
        openWithLoader(texts, "0.29.0");
        assertEquals(ServerType.QUILT, type());
        assertEquals("0.29.0", chosenBuild());
        assertEquals(List.of(texts.get("create.build.recommended", "0.31.0"), "0.30.2", "0.29.0"), builds());
        press(ButtonBar.ButtonData.OK_DONE);
        assertTrue(Files.exists(created().resolve("libraries/org/quiltmc/quilt-loader/0.29.0")));
    }

    /**
     * The mods may need it, so it is suggested even if other beta versions are hidden.
     */
    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void marksUnstableLoaderOfTheClient(String language) throws Exception {
        Texts texts = new Texts(language);
        openWithLoader(texts, "0.30.0-beta.1");
        assertEquals("0.30.0-beta.1", chosenBuild());
        assertTrue(builds().contains(texts.get("client.unstable", "0.30.0-beta.1")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.1.0", "../../etc", ""})
    void recommendsLoaderIfTheOneOfTheClientIsNotOffered(String loader) throws Exception {
        openWithLoader(new Texts("en"), loader);
        assertEquals("0.31.0", chosenBuild());
        assertEquals(List.of("0.31.0 (recommended)", "0.30.2", "0.29.0"), builds());
        TestWindow.onInterface(() -> {
            find("clientUnstableBuilds", MFXToggleButton.class).setSelected(true);
            return null;
        });
        assertEquals("0.31.0", chosenBuild());
        assertEquals(4, builds().size());
    }

    /**
     * The version of Fabric says nothing about Quilt.
     */
    @Test
    void ignoresVersionOfAnotherLoader() throws Exception {
        TestMods.write(
                client.resolve("logs/latest.log"),
                "[12:00:00] [main/INFO]: Loading Minecraft 1.21.1 with Fabric Loader 0.29.0\n"
        );
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        serveQuilt(Behavior.SUCCEED);
        service.fail("/v2/versions/game", 500);
        open(new Texts("en"));
        TestWindow.awaitTrue("The error is not shown", this::isPossibleWithoutVersion);
        select("clientType", 2);
        awaitVersion("1.21.1");
        assertEquals("0.31.0", chosenBuild());
        select("clientType", 0);
        awaitVersion("1.21.1");
        assertFalse(TestWindow.onInterface(() -> build().isVisible()));
        assertNull(chosenBuild());
        assertTrue(isPossible());
    }

    @Test
    void ignoresLateBuildsOfEarlierVersion() throws Exception {
        writeQuiltLog("1.21.1");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        serveQuilt(Behavior.SUCCEED);
        service.serve("/v3/versions/loader/1.21.4", "[{'loader':{'version':'0.29.0'}}]");
        CountDownLatch late = service.delay("/v3/versions/loader/1.21.1");
        open(new Texts("en"));
        TestWindow.awaitTrue("Nothing was requested", () -> service.requests().contains("/v3/versions/loader/1.21.1"));
        assertFalse(isPossible());
        select("clientVersion", 0);
        awaitVersion("1.21.4");
        assertEquals(List.of("0.29.0 (recommended)"), builds());
        late.countDown();
        Thread.sleep(500);
        assertEquals(List.of("0.29.0 (recommended)"), builds());
        assertTrue(isPossible());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void repeatsFailedListOfBuilds(String language) throws Exception {
        Texts texts = new Texts(language);
        writeQuiltLog("1.21.1");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        serveQuilt(Behavior.SUCCEED);
        service.serve("/v3/versions/loader/1.21.1", "[]");
        open(texts);
        awaitStatus(texts.get("error.download.no-build", "1.21.1"));
        assertNull(chosenBuild());
        assertTrue(isPossible());
        serveQuilt(Behavior.SUCCEED);
        press(ButtonBar.ButtonData.OK_DONE);
        awaitVersion("1.21.1");
        awaitStatus("");
        assertEquals("0.30.2", chosenBuild());
        assertEquals(List.of(), manager.servers());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    @SuppressWarnings("unchecked")
    void showsIconsOfTypes(String language) throws Exception {
        Texts texts = new Texts(language);
        open(texts);
        ComboBox<ServerType> types = TestWindow.onInterface(() -> find("clientType", ComboBox.class));
        TypeLists.assertIcons(types, texts);
    }
}
