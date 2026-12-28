package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.download.ReleaseCheck;
import io.github.justedlev.spawnhelm.download.VersionCatalog;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.LogSystem;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.mods.catalog.ModCatalog;
import io.github.justedlev.spawnhelm.mods.catalog.ServerMods;
import io.github.justedlev.spawnhelm.server.BackupScheduler;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.UsageMonitor;
import io.github.justedlev.spawnhelm.ui.Background;
import io.github.justedlev.spawnhelm.ui.Dialogs;
import io.github.justedlev.spawnhelm.ui.MainController;
import io.github.justedlev.spawnhelm.ui.ReleaseNotice;
import io.github.justedlev.spawnhelm.ui.Texts;
import io.github.justedlev.spawnhelm.ui.Themes;
import io.github.justedlev.spawnhelm.ui.TitleBars;
import io.github.justedlev.spawnhelm.ui.UiContext;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.vavr.control.Try;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.text.Font;
import javafx.stage.Stage;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
public class SpawnhelmApplication extends Application {

    /**
     * What {@link #main} has prepared, because JavaFX creates this class itself. Null in tests, which do not call it.
     */
    private static Startup prepared;

    private final Startup startup;
    private final AppStorage storage;
    private final Configuration configuration;
    private final VersionCatalog catalog;
    private final ServerMods mods;
    private final Background background = new Background();
    private final BackupScheduler scheduler;
    private ServerManager manager;
    private UsageMonitor usage;
    private MainController controller;
    private ReleaseNotice releaseNotice;
    private Themes themes;
    private Stage stage;
    private AppStorage.Settings settings;

    public SpawnhelmApplication() {
        this(prepared == null ? Startup.reserve(AppStorage.create()) : prepared);
    }

    SpawnhelmApplication(Startup startup) {
        this.startup = startup;
        storage = startup.storage();
        configuration = startup.configuration();
        catalog = new VersionCatalog(configuration);
        mods = new ServerMods(new ModCatalog(configuration));
        scheduler = new BackupScheduler(Clock.systemDefaultZone(), configuration.backupRetryDelay());
    }

    @Override
    public void start(Stage primaryStage) throws IOException {
        stage = primaryStage;
        try {
            startup.checkReserved();
            settings = storage.loadSettings();
            manager = new ServerManager(storage, configuration);
        } catch (IOException e) {
            LOG.error("The application cannot start", e);
            // The user can solve the problem and start again while the message is still open.
            startup.close();
            // Continuing with an empty list would overwrite the saved servers.
            Texts texts = new Texts("en");
            new Dialogs(null, texts, createThemes(Theme.DARK)).error(texts.get("error.startup", e.getMessage()));
            Platform.exit();
            return;
        } catch (UserException e) {
            AppStorage.Settings saved = savedSettings();
            new Dialogs(null, new Texts(saved.language()), createThemes(saved.theme())).error(e);
            Platform.exit();
            return;
        }
        // Independent of the window content, so the history survives a change of the language.
        usage = new UsageMonitor(configuration.usageInterval(), manager::servers);
        Runtime.getRuntime().addShutdownHook(new Thread(manager::stopAll));

        for (String style : List.of("Regular", "Bold")) {
            Font.loadFont(
                    MFXButton.class.getResourceAsStream(
                            "/io/github/palexdev/materialfx/fonts/OpenSans/OpenSans-" + style + ".ttf"), 13
            );
        }
        releaseNotice = new ReleaseNotice(
                new ReleaseCheck(configuration), background, settings.checkReleases(),
                enabled -> saveOrShowError(settings.withCheckReleases(enabled))
        );
        themes = createThemes(settings.theme());
        TitleBars.extend(stage);
        // Still shown in the task bar.
        stage.setTitle("Spawnhelm");
        stage.getIcons().add(new Image(Objects.requireNonNull(
                getClass().getResourceAsStream("/gui/assets/icon.png"))));
        stage.setMinWidth(980);
        stage.setMinHeight(600);
        stage.setOnCloseRequest(event -> {
            event.consume();
            controller.exit();
        });
        show(settings.language());
        stage.show();
        // Runs independently of the window content, which is replaced when the language changes.
        Timeline backups = new Timeline(new KeyFrame(javafx.util.Duration.seconds(10), event -> checkBackups()));
        backups.setCycleCount(Animation.INDEFINITE);
        backups.play();
        checkFolders();
    }

    /**
     * Not before the window opens, because a drive that is not connected can take long to answer.
     */
    private void checkFolders() {
        background.run(
                manager::findSharedFolders, shared -> controller.showSharedFolders(shared),
                error -> LOG.error("The folders of the servers were not compared", error)
        );
    }

    private void checkBackups() {
        List<Server> servers = manager.servers();
        // Failures are kept in the servers, where the window finds them.
        background.run(
                () -> {
                    scheduler.check(servers);
                    return null;
                }, result -> {
                }, error -> {
                }
        );
    }

    /**
     * The language and the theme for errors that appear before the settings are loaded.
     */
    private AppStorage.Settings savedSettings() {
        return Try.of(storage::loadSettings)
                .recover(
                        IOException.class,
                        e -> new AppStorage.Settings("en", Map.of(), true, Theme.DARK, true, true, true)
                )
                .get();
    }

    private Themes createThemes(Theme theme) {
        return new Themes(
                theme, Platform.getPreferences().colorSchemeProperty(),
                chosen -> saveOrShowError(settings.withTheme(chosen))
        );
    }

    private void show(String language) throws IOException {
        if (controller != null) {
            controller.dispose();
        }
        Texts texts = new Texts(language);
        UiContext context = new UiContext(
                configuration, manager, storage.serversDirectory(), catalog, mods,
                background, texts, new Dialogs(stage, texts, themes),
                uri -> getHostServices().showDocument(uri), this::changeLanguage, settings.shortcuts(),
                shortcuts -> saveOrShowError(settings.withShortcuts(shortcuts)), settings.wrapLines(),
                wrap -> saveOrShowError(settings.withWrapLines(wrap)), settings.showPlayers(),
                show -> saveOrShowError(settings.withShowPlayers(show)), settings.showServers(),
                show -> saveOrShowError(settings.withShowServers(show)), themes, releaseNotice,
                startup.isUnprotected()
        );
        FXMLLoader loader = new FXMLLoader(getClass().getResource("/gui/main.fxml"), texts.bundle());
        loader.setControllerFactory(type -> create(type, context));
        Parent root = loader.load();
        controller = loader.getController();
        if (stage.getScene() == null) {
            stage.setScene(new Scene(root, 1120, 760));
        } else {
            stage.getScene().setRoot(root);
        }
        themes.apply(stage);
    }

    private void changeLanguage(String language) {
        try {
            save(settings.withLanguage(language));
            show(language);
        } catch (IOException e) {
            Texts texts = new Texts(language);
            new Dialogs(stage, texts, themes).error(texts.describe(e));
        }
    }

    private void saveOrShowError(AppStorage.Settings changed) {
        try {
            save(changed);
        } catch (IOException e) {
            new Dialogs(stage, new Texts(settings.language()), themes).error(e);
        }
    }

    private void save(AppStorage.Settings changed) throws IOException {
        storage.saveSettings(changed);
        settings = changed;
    }

    @Override
    public void stop() {
        LOG.info("Spawnhelm closes");
        if (usage != null) {
            usage.close();
        }
        if (themes != null) {
            themes.close();
        }
        if (controller != null) {
            controller.dispose();
        }
    }

    private static Object create(Class<?> type, UiContext context) {
        try {
            return type.getConstructor(UiContext.class).newInstance(context);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) {
        LogSystem.startConsole();
        prepared = Startup.reserve(AppStorage.create());
        // Before JavaFX, so that its failures are in the file too.
        prepared.startLog();
        launch(args);
    }
}
