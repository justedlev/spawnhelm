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
import java.util.Optional;

@Slf4j
public class SpawnhelmApplication extends Application {

    /**
     * Why the data of an older version could not be taken over, or null. JavaFX creates this class itself, so the
     * problem cannot be passed to it.
     */
    private static UserException dataProblem;

    private final AppStorage storage = AppStorage.create();
    /**
     * Mistakes in the file have already been logged at the start of the program.
     */
    private final Configuration configuration = Configuration.load(storage.configurationFile()).configuration();
    private final VersionCatalog catalog = new VersionCatalog(configuration);
    private final ServerMods mods = new ServerMods(new ModCatalog(configuration));
    private final Background background = new Background();
    private final BackupScheduler scheduler = new BackupScheduler(
            Clock.systemDefaultZone(),
            configuration.backupRetryDelay()
    );
    private ServerManager manager;
    private UsageMonitor usage;
    private MainController controller;
    private ReleaseNotice releaseNotice;
    private Themes themes;
    private Stage stage;
    private AppStorage.Settings settings;

    @Override
    public void start(Stage primaryStage) throws IOException {
        stage = primaryStage;
        try {
            if (dataProblem != null) {
                throw dataProblem;
            }
            storage.checkWritable();
            storage.lock();
            settings = storage.loadSettings();
            manager = new ServerManager(storage, configuration);
        } catch (IOException e) {
            LOG.error("The application cannot start", e);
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
                show -> saveOrShowError(settings.withShowServers(show)), themes, releaseNotice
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
        dataProblem = prepare(AppStorage.create()).orElse(null);
        launch(args);
    }

    /**
     * Takes over the data of an older version and starts the log. The log file needs the data folder, so there is none
     * if this fails: the new folder would stop the next attempt.
     *
     * @return the problem that the window has to show instead of the servers
     */
    static Optional<UserException> prepare(AppStorage storage) {
        try {
            storage.moveOldData();
        } catch (UserException e) {
            return Optional.of(e);
        }
        startLog(storage);
        return Optional.empty();
    }

    static void startLog(AppStorage storage) {
        Configuration.Loaded loaded = Configuration.load(storage.configurationFile());
        LogSystem.start(storage.logDirectory(), loaded.configuration());
        // Only the packaged jar file knows its version.
        String version = SpawnhelmApplication.class.getPackage().getImplementationVersion();
        LOG.info("Spawnhelm " + (version == null ? "(development version)" : version) + " started, Java "
                + System.getProperty("java.version") + ", " + System.getProperty("os.name") + " "
                + System.getProperty("os.version"));
        loaded.problems().forEach(LOG::warn);
    }
}
