package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.download.FakeInstaller;
import io.github.justedlev.spawnhelm.download.FakeInstaller.Behavior;
import io.github.justedlev.spawnhelm.download.FakeService;
import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import io.github.justedlev.spawnhelm.download.VersionCatalog;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.mods.local.GameSetup;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.ServerSetup;
import io.github.justedlev.spawnhelm.server.Workers;
import io.github.palexdev.materialfx.controls.MFXToggleButton;
import javafx.application.ColorScheme;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Creates servers in the dialog, with a local web server and an imitation of the installers.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(180)
class NewServerDialogTest {

    private final Background background = new Background(new Workers(Workers.LIGHT, new Workers.Limits(1, 1)));

    @TempDir
    Path servers;

    private FakeService service;
    private NewServerDialog dialog;

    @BeforeEach
    void setUp() throws Exception {
        service = new FakeService();
        service.serve(
                "/manifest",
                "{'versions':[{'id':'1.20.1','type':'release','url':'B/minecraft'},"
                        + "{'id':'1.21.1','type':'release','url':'B/minecraft'}]}"
        );
        service.serve("/minecraft", "{'javaVersion':{'majorVersion':17}}");
        service.serve("/promotions", "{'promos':{'1.20.1-recommended':'47.4.0'}}");
        service.serve(
                "/net/minecraftforge/forge/maven-metadata.xml",
                "<metadata><version>1.20.1-47.4.0</version></metadata>".getBytes(StandardCharsets.UTF_8)
        );
        service.serve(
                "/net/neoforged/neoforge/maven-metadata.xml",
                ("<metadata><version>21.1.268</version>"
                        + "<version>26.4.1.5-beta</version></metadata>").getBytes(StandardCharsets.UTF_8)
        );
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

    /**
     * Opens the dialog, chooses Forge, and starts the installation.
     */
    private void createForge(Texts texts, Behavior behavior) throws Exception {
        serveInstaller(
                "/net/minecraftforge/forge/1.20.1-47.4.0/forge-1.20.1-47.4.0-installer.jar",
                FakeInstaller.jar(behavior, FakeInstaller.FORGE)
        );
        create(texts, "forge");
    }

    /**
     * Opens the dialog, chooses NeoForge, and starts the installation.
     */
    private void createNeoForge(Texts texts, Behavior behavior) throws Exception {
        serveInstaller(
                "/net/neoforged/neoforge/21.1.268/neoforge-21.1.268-installer.jar",
                FakeInstaller.jar(behavior, FakeInstaller.NEOFORGE)
        );
        create(texts, "neoforge");
    }

    private void serveInstaller(String installer, byte[] jar) throws Exception {
        service.serve(installer, jar);
        service.serve(
                installer + ".sha256",
                HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(jar)).getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * Opens the dialog, chooses the type, and starts the download.
     */
    private void create(Texts texts, String type) throws Exception {
        open(texts);
        select(type);
        awaitReady();
        assertTrue(hasLabel(texts.get("create.note." + type)::equals));
        press();
    }

    private void press() throws Exception {
        TestWindow.onInterface(() -> {
            createButton().fire();
            return null;
        });
    }

    /**
     * Opens the dialog and waits for the versions from Mojang.
     */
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
            dialog = new NewServerDialog(new UiContext(
                    downloads,
                    defaults.servers(),
                    defaults.folderTimeout(),
                    null,
                    null,
                    servers,
                    new VersionCatalog(downloads),
                    null,
                    null,
                    null,
                    background,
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
            return null;
        });
        awaitReady();
    }

    private void select(String type) throws Exception {
        TestWindow.onInterface(() -> {
            ComboBox<?> types = comboBoxes().filter(box -> box.getItems().size() > 1).findFirst().orElseThrow();
            types.getSelectionModel().select(types.getItems().stream()
                    .map(Object::toString)
                    .toList()
                    .indexOf(type.toUpperCase(Locale.ROOT)));
            return null;
        });
    }

    private void awaitReady() throws Exception {
        TestWindow.awaitTrue(
                "The versions were not loaded",
                () -> !createButton().isDisabled()
                        && comboBoxes().allMatch(box -> box.getValue() != null)
        );
    }

    private Button createButton() {
        return dialog.getDialogPane().getButtonTypes().stream()
                .filter(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE)
                .map(type -> (Button) dialog.getDialogPane().lookupButton(type))
                .findFirst()
                .orElseThrow();
    }

    private Stream<ComboBox<?>> comboBoxes() {
        return dialog.getDialogPane().lookupAll(".combo-box").stream()
                .filter(Node::isVisible)
                .map(node -> (ComboBox<?>) node);
    }

    private boolean hasLabel(Predicate<String> text) throws Exception {
        return TestWindow.onInterface(() -> dialog.getDialogPane().lookupAll(".label").stream()
                .filter(Node::isVisible)
                .filter(Label.class::isInstance)
                .anyMatch(label -> text.test(((Label) label).getText())));
    }

    private List<Path> folders() throws Exception {
        try (Stream<Path> files = Files.list(servers)) {
            return files.toList();
        }
    }

    @Test
    void createsForgeServer() throws Exception {
        createForge(new Texts("en"), Behavior.SUCCEED);
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        ServerProfile profile = dialog.getResult();
        assertEquals(servers.resolve("Survival"), profile.directoryPath());
        assertTrue(profile.jarName().startsWith("run."), profile.jarName());
        assertEquals(1024, profile.minRamMb());
        // From the options that the installer has created.
        assertEquals(3072, profile.maxRamMb());
    }

    @Test
    void createsNeoForgeServer() throws Exception {
        createNeoForge(new Texts("en"), Behavior.SUCCEED);
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        ServerProfile profile = dialog.getResult();
        assertEquals(servers.resolve("Survival"), profile.directoryPath());
        assertEquals(new GameSetup(Loader.NEOFORGE, "1.21.1"), ServerSetup.detectCertain(profile));
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void showsFailedNeoForgeInstallation(String language) throws Exception {
        Texts texts = new Texts(language);
        createNeoForge(texts, Behavior.FAIL);
        String message = texts.get(
                "error.install.failed",
                "Установка\njava.io.IOException: Read timed out\nThere was an error during installation"
        );
        TestWindow.awaitTrue("The error is not shown", () -> hasLabel(message::equals));
        assertNull(dialog.getResult());
        assertEquals(List.of(), folders());
    }

    /**
     * Opens the dialog, chooses Quilt, and starts the installation.
     */
    private void createQuilt(Texts texts, Behavior behavior) throws Exception {
        byte[] server = "minecraft content".getBytes(StandardCharsets.UTF_8);
        byte[] installer = FakeInstaller.jar(behavior, FakeInstaller.QUILT);
        service.serve(
                "/minecraft",
                "{'downloads':{'server':{'url':'B/server.jar','sha1':'"
                        + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(server)) + "'}}}"
        );
        service.serve("/server.jar", server);
        service.serve("/v3/versions/game", "[{'version':'1.21.1','stable':true}]");
        service.serve("/v3/versions/loader", "[{'version':'0.30.2'}]");
        service.serve("/v3/versions/loader/1.21.1", "[{'loader':{'version':'0.30.2'}}]");
        service.serve("/v3/versions/loader/1.21.1/0.30.2", "{}");
        service.serve(
                "/v3/versions/installer",
                "[{'version':'0.15.1','url':'B/quilt.jar','hashes':{'sha256':'"
                        + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(installer)) + "'}}]"
        );
        service.serve("/quilt.jar", installer);
        create(texts, "quilt");
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void createsQuiltServer(String language) throws Exception {
        createQuilt(new Texts(language), Behavior.SUCCEED);
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        ServerProfile profile = dialog.getResult();
        assertEquals(servers.resolve("Survival"), profile.directoryPath());
        assertEquals("quilt-server-launch.jar", profile.jarName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void showsFailedQuiltInstallation(String language) throws Exception {
        Texts texts = new Texts(language);
        createQuilt(texts, Behavior.FAIL);
        String message = texts.get("error.install.failed", "Installing libraries\njava.io.IOException: Read timed out");
        TestWindow.awaitTrue("The error is not shown", () -> hasLabel(message::equals));
        assertNull(dialog.getResult());
        assertEquals(List.of(), folders());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void createsFoliaServer(String language) throws Exception {
        byte[] jar = "folia content".getBytes(StandardCharsets.UTF_8);
        service.serve(
                "/graphql",
                "{'data':{'project':{'versions':{'nodes':["
                        + "{'key':'1.21.1','stable':{'nodes':[{'number':7}]},'latest':{'nodes':[{'number':7}]}}]}}}}"
        );
        service.serve("/v3/projects/folia/versions/1.21.1/builds", "[{'id':7,'channel':'STABLE'}]");
        service.serve("/v3/projects/folia/versions/1.21.1", "{'version':{'java':{'version':{'minimum':21}}}}");
        service.serve(
                "/v3/projects/folia/versions/1.21.1/builds/7",
                "{'downloads':{'server:default':{'url':'B/folia.jar','size':13,'checksums':{'sha256':'"
                        + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar)) + "'}}}}"
        );
        service.serve("/folia.jar", jar);
        create(new Texts(language), "folia");
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        assertEquals("server.jar", dialog.getResult().jarName());
        assertArrayEquals(jar, Files.readAllBytes(servers.resolve("Survival").resolve("server.jar")));
    }

    @Test
    void createsPurpurServer() throws Exception {
        byte[] jar = "purpur content".getBytes(StandardCharsets.UTF_8);
        servePurpur("{'build':'7','result':'SUCCESS','md5':'"
                + HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(jar)) + "'}");
        service.serve("/v2/purpur/1.20.1/7/download", jar);
        create(new Texts("en"), "purpur");
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        ServerProfile profile = dialog.getResult();
        assertEquals("server.jar", profile.jarName());
        assertArrayEquals(jar, Files.readAllBytes(servers.resolve("Survival").resolve("server.jar")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void showsMissingPurpurBuild(String language) throws Exception {
        Texts texts = new Texts(language);
        servePurpur("{'build':'7','result':'FAILURE','md5':''}");
        create(texts, "purpur");
        TestWindow.awaitTrue(
                "The error is not shown",
                () -> hasLabel(texts.get("error.download.build-gone", "7", "1.20.1")::equals)
        );
        assertEquals(texts.get("create.retry"), TestWindow.onInterface(() -> createButton().getText()));
        assertEquals(List.of(), folders());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void tellsThatDownloadWaits(String language) throws Exception {
        Texts texts = new Texts(language);
        CountDownLatch finish = new CountDownLatch(1);
        occupy(finish);
        servePurpur("{'build':'7','result':'FAILURE','md5':''}");
        create(texts, "purpur");
        assertTrue(hasLabel(texts.get("work.waiting")::equals));
        finish.countDown();
        TestWindow.awaitTrue(
                "The download has not begun",
                () -> hasLabel(texts.get("error.download.build-gone", "7", "1.20.1")::equals)
        );
    }

    /**
     * Otherwise, the dialog would show its progress forever.
     */
    @Test
    void showsThatTooMuchWaits() throws Exception {
        Texts texts = new Texts("en");
        CountDownLatch finish = new CountDownLatch(1);
        occupy(finish);
        occupy(finish);
        try {
            servePurpur("{'build':'7','result':'FAILURE','md5':''}");
            create(texts, "purpur");
            TestWindow.awaitTrue(
                    "The refusal is not shown",
                    () -> hasLabel(texts.get("error.background.full")::equals)
            );
            assertEquals(texts.get("create.retry"), TestWindow.onInterface(() -> createButton().getText()));
        } finally {
            finish.countDown();
        }
    }

    /**
     * Takes the only place for heavy work, or waits for it.
     */
    private void occupy(CountDownLatch finish) throws Exception {
        TestWindow.onInterface(() -> background.runHeavy(
                () -> {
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
    }

    private void servePurpur(String build) {
        service.serve("/v2/purpur", "{'metadata':{'current':'1.20.1'},'versions':['1.20.1']}");
        service.serve("/v2/purpur/1.20.1", "{'builds':{'all':[{'build':'7','result':'SUCCESS'}]}}");
        service.serve("/v2/purpur/1.20.1/7", build);
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void showsFailedInstallation(String language) throws Exception {
        Texts texts = new Texts(language);
        createForge(texts, Behavior.FAIL);
        String message = texts.get(
                "error.install.failed",
                "Установка\njava.io.IOException: Read timed out\nThere was an error during installation"
        );
        TestWindow.awaitTrue("The error is not shown", () -> hasLabel(message::equals));
        assertEquals(texts.get("create.retry"), TestWindow.onInterface(() -> createButton().getText()));
        assertNull(dialog.getResult());
        assertEquals(List.of(), folders());
    }

    @Test
    void stopsInstallationWhenClosed() throws Exception {
        Texts texts = new Texts("en");
        createForge(texts, Behavior.WAIT);
        TestWindow.awaitTrue("The installation is not shown", () -> hasLabel(texts.get("create.installing")::equals));
        TestWindow.awaitTrue(
                "The installer did not start",
                () -> Files.exists(servers.resolve("Survival").resolve("waiting"))
        );
        TestWindow.onInterface(() -> {
            dialog.close();
            return null;
        });
        TestWindow.awaitTrue("The files were not deleted", () -> folders().isEmpty());
        assertNull(dialog.getResult());
    }

    private void serveFabric() {
        service.serve(
                "/v2/versions/game",
                "[{'version':'26.1-rc-1','stable':false},{'version':'1.21.1','stable':true},"
                        + "{'version':'1.20.1','stable':true}]"
        );
        service.serve("/v2/versions/installer", "[{'version':'2.0','stable':true}]");
        for (String minecraft : List.of("26.1-rc-1", "1.21.1", "1.20.1")) {
            // The loaders differ in reality only for other types, but this shows which list is used.
            String old = minecraft.equals("1.20.1") ? "0.14.0" : "0.15.0";
            service.serve(
                    "/v2/versions/loader/" + minecraft,
                    "[{'loader':{'version':'0.20.0','stable':false}},{'loader':{'version':'0.19.4','stable':true}},"
                            + "{'loader':{'version':'" + old + "','stable':false}}]"
            );
        }
    }

    private void chooseFabric(Texts texts) throws Exception {
        serveFabric();
        open(texts);
        select("fabric");
        awaitReady();
    }

    @SuppressWarnings("unchecked")
    private ComboBox<Build> builds() {
        return (ComboBox<Build>) dialog.getDialogPane().lookup("#build");
    }

    /**
     * The versions of Minecraft are in the second list, after the types.
     */
    @SuppressWarnings("unchecked")
    private ComboBox<Version> versions() {
        return (ComboBox<Version>) comboBoxes().skip(1).findFirst().orElseThrow();
    }

    private List<String> shownBuilds() throws Exception {
        return TestWindow.onInterface(() -> builds().getItems().stream()
                .map(build -> builds().getConverter().toString(build))
                .toList());
    }

    private String chosenBuild() throws Exception {
        return TestWindow.onInterface(() -> builds().getValue() == null ? null : builds().getValue().id());
    }

    private String chosenVersion() throws Exception {
        return TestWindow.onInterface(() -> versions().getValue().id());
    }

    private void chooseBuild(String id) throws Exception {
        TestWindow.onInterface(() -> {
            builds().setValue(builds().getItems().stream()
                    .filter(build -> build.id().equals(id))
                    .findFirst()
                    .orElseThrow());
            return null;
        });
    }

    private void chooseVersion(String id) throws Exception {
        TestWindow.onInterface(() -> {
            versions().setValue(versions().getItems().stream()
                    .filter(version -> version.id().equals(id))
                    .findFirst()
                    .orElseThrow());
            return null;
        });
    }

    private void showUnstable(boolean shown) throws Exception {
        TestWindow.onInterface(() -> {
            MFXToggleButton button = (MFXToggleButton) dialog.getDialogPane().lookup(".mfx-toggle-button");
            if (button.isSelected() != shown) {
                button.fire();
            }
            return null;
        });
    }

    private boolean isPossible() throws Exception {
        return TestWindow.onInterface(() -> !createButton().isDisabled());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void offersRecommendedAndOtherLoaders(String language) throws Exception {
        Texts texts = new Texts(language);
        chooseFabric(texts);
        assertTrue(hasLabel(texts.get("create.build.loader")::equals));
        assertEquals("0.19.4", chosenBuild());
        assertEquals(List.of(texts.get("create.build.recommended", "0.19.4"), "0.15.0"), shownBuilds());

        chooseBuild("0.15.0");
        showUnstable(true);
        // The switch adds snapshots and loaders, but what is chosen stays.
        assertEquals("1.21.1", chosenVersion());
        assertEquals("0.15.0", chosenBuild());
        assertEquals(
                List.of(
                        texts.get("client.unstable", "0.20.0"),
                        texts.get("create.build.recommended", "0.19.4"),
                        "0.15.0"
                ),
                shownBuilds()
        );
        chooseBuild("0.20.0");
        showUnstable(false);
        assertEquals("0.19.4", chosenBuild());

        select("purpur");
        assertNull(chosenBuild());
    }

    @Test
    void hidesBuildsOfVanilla() throws Exception {
        Texts texts = new Texts("en");
        chooseFabric(texts);
        assertTrue(TestWindow.onInterface(() -> builds().isVisible()));
        select("vanilla");
        awaitReady();
        assertFalse(TestWindow.onInterface(() -> builds().isVisible()));
        assertFalse(hasLabel(texts.get("create.build.loader")::equals));
        assertNull(chosenBuild());
        assertTrue(isPossible());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void installsChosenBuildOrExplainsThatItIsGone(String language) throws Exception {
        byte[] jar = "purpur content".getBytes(StandardCharsets.UTF_8);
        String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(jar));
        Texts texts = new Texts(language);
        service.serve("/v2/purpur", "{'metadata':{'current':'1.20.1'},'versions':['1.20.1']}");
        service.serve(
                "/v2/purpur/1.20.1",
                "{'builds':{'all':[{'build':'6','result':'SUCCESS'},{'build':'7','result':'SUCCESS'}]}}"
        );
        service.serve("/v2/purpur/1.20.1/7", "{'build':'7','result':'SUCCESS','md5':'" + md5 + "'}");
        service.serve("/v2/purpur/1.20.1/7/download", jar);
        open(texts);
        select("purpur");
        awaitReady();
        assertTrue(hasLabel(texts.get("create.build.server")::equals));
        chooseBuild("6");
        press();
        TestWindow.awaitTrue(
                "The error is not shown",
                () -> hasLabel(texts.get("error.download.build-gone", "6", "1.20.1")::equals)
        );
        assertEquals("6", chosenBuild());
        assertEquals(List.of(), folders());
        assertNull(service.received("/v2/purpur/1.20.1/7"));

        service.serve("/v2/purpur/1.20.1/6", "{'build':'6','result':'SUCCESS','md5':'" + md5 + "'}");
        service.serve("/v2/purpur/1.20.1/6/download", jar);
        press();
        TestWindow.awaitTrue("The dialog is still open", () -> !dialog.isShowing());
        assertArrayEquals(jar, Files.readAllBytes(servers.resolve("Survival/server.jar")));
        assertNull(service.received("/v2/purpur/1.20.1/7"));
    }

    /**
     * The answer for the first version arrives after the one for the second.
     */
    @Test
    void ignoresLateBuildsOfEarlierVersion() throws Exception {
        serveFabric();
        CountDownLatch late = service.delay("/v2/versions/loader/1.21.1");
        open(new Texts("en"));
        select("fabric");
        TestWindow.awaitTrue("Nothing was requested", () -> service.requests().contains("/v2/versions/loader/1.21.1"));
        assertFalse(isPossible());
        assertNull(chosenBuild());
        // Nothing blocks the choice of another version.
        assertFalse(TestWindow.onInterface(() -> versions().isDisabled()));
        chooseVersion("1.20.1");
        awaitReady();
        List<String> expected = List.of("0.19.4 (recommended)", "0.14.0");
        assertEquals(expected, shownBuilds());
        late.countDown();
        Thread.sleep(500);
        assertEquals(expected, shownBuilds());
    }

    @Test
    void ignoresLateBuildsOfEarlierType() throws Exception {
        serveFabric();
        CountDownLatch late = service.delay("/v2/versions/loader/1.21.1");
        open(new Texts("en"));
        select("fabric");
        TestWindow.awaitTrue("Nothing was requested", () -> service.requests().contains("/v2/versions/loader/1.21.1"));
        select("neoforge");
        awaitReady();
        assertEquals("21.1.268", chosenBuild());
        late.countDown();
        Thread.sleep(500);
        assertEquals("21.1.268", chosenBuild());
    }

    @Test
    void forgetsBuildThatDoesNotFitAnymore() throws Exception {
        chooseFabric(new Texts("en"));
        chooseBuild("0.15.0");
        CountDownLatch slow = service.delay("/v2/versions/loader/1.20.1");
        chooseVersion("1.20.1");
        assertNull(chosenBuild());
        assertFalse(isPossible());
        slow.countDown();
        awaitReady();
        assertEquals("0.19.4", chosenBuild());
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void repeatsFailedListOfBuilds(String language) throws Exception {
        Texts texts = new Texts(language);
        serveFabric();
        service.serve("/v2/versions/loader/1.21.1", "no json");
        open(texts);
        select("fabric");
        TestWindow.awaitTrue(
                "The error is not shown",
                () -> createButton().getText().equals(texts.get("create.retry")) && !createButton().isDisabled()
        );
        assertNull(chosenBuild());
        serveFabric();
        press();
        awaitReady();
        assertEquals("0.19.4", chosenBuild());
        assertEquals(texts.get("create.button"), TestWindow.onInterface(() -> createButton().getText()));
        assertEquals(List.of(), folders());
    }

    @Test
    void createsNothingWithoutVersion() throws Exception {
        Texts texts = new Texts("en");
        service.serve("/v2/versions/game", "[{'version':'26.1-rc-1','stable':false}]");
        open(texts);
        select("fabric");
        TestWindow.awaitTrue("The hint is not shown", () -> hasLabel(texts.get("error.version.empty")::equals));
        assertFalse(isPossible());
    }

    /**
     * There can be hundreds of builds.
     */
    @Test
    void findsBuildByTyping() throws Exception {
        serveManyBuilds();
        open(new Texts("en"));
        select("neoforge");
        awaitReady();
        assertEquals("21.1.300", chosenBuild());
        type("21.1.12");
        assertEquals("21.1.129", chosenBuild());
        type("5");
        assertEquals("21.1.125", chosenBuild());
    }

    private void type(String text) throws Exception {
        TestWindow.onInterface(() -> {
            text.chars().mapToObj(Character::toString).forEach(character -> builds().fireEvent(new KeyEvent(
                    KeyEvent.KEY_TYPED,
                    character,
                    "",
                    KeyCode.UNDEFINED,
                    false,
                    false,
                    false,
                    false
            )));
            return null;
        });
    }

    private void serveManyBuilds() {
        service.serve(
                "/net/neoforged/neoforge/maven-metadata.xml",
                IntStream.rangeClosed(1, 300)
                        .mapToObj(number -> "<version>21.1." + number + "</version>")
                        .collect(Collectors.joining("", "<metadata>", "</metadata>"))
                        .getBytes(StandardCharsets.UTF_8)
        );
    }

    @Test
    void showsChosenBuildWhenTheListOpens() throws Exception {
        serveManyBuilds();
        open(new Texts("en"));
        select("neoforge");
        awaitReady();
        chooseBuild("21.1.100");
        TestWindow.onInterface(() -> {
            builds().show();
            return null;
        });
        TestWindow.awaitTrue(
                "The chosen build is outside the visible part",
                () -> ((ComboBoxListViewSkin<?>) builds().getSkin()).getPopupContent().lookupAll(".list-cell").stream()
                        .map(node -> (ListCell<?>) node)
                        .anyMatch(cell -> cell.isVisible() && cell.getItem() instanceof Build build
                                && build.id().equals("21.1.100"))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    @SuppressWarnings("unchecked")
    void showsIconsOfTypes(String language) throws Exception {
        Texts texts = new Texts(language);
        open(texts);
        ComboBox<ServerType> types =
                TestWindow.onInterface(() -> (ComboBox<ServerType>) comboBoxes().findFirst().orElseThrow());
        TypeLists.assertIcons(types, texts);
    }
}
