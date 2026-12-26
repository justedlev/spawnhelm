package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.download.ReleaseCheck;
import io.github.justedlev.spawnkeeper.download.VersionCatalog;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.LogSystem;
import io.github.justedlev.spawnkeeper.model.Theme;
import io.github.justedlev.spawnkeeper.mods.catalog.ModCatalog;
import io.github.justedlev.spawnkeeper.mods.catalog.ServerMods;
import io.github.justedlev.spawnkeeper.server.BackupScheduler;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerManager;
import io.github.justedlev.spawnkeeper.server.UsageMonitor;
import io.github.justedlev.spawnkeeper.ui.Background;
import io.github.justedlev.spawnkeeper.ui.Dialogs;
import io.github.justedlev.spawnkeeper.ui.MainController;
import io.github.justedlev.spawnkeeper.ui.ReleaseNotice;
import io.github.justedlev.spawnkeeper.ui.Texts;
import io.github.justedlev.spawnkeeper.ui.Themes;
import io.github.justedlev.spawnkeeper.ui.TitleBars;
import io.github.justedlev.spawnkeeper.ui.UiContext;
import io.github.justedlev.spawnkeeper.update.AppUpdater;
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
import java.util.function.Consumer;

@Slf4j
public class SpawnkeeperApplication extends Application {

    /**
     * What {@link #main} has prepared, because JavaFX creates the application itself. Null in tests, which create it
     * without {@code main}.
     */
    private static Startup prepared;

    private final Startup startup = prepared == null ? new Startup(AppStorage.create()) : prepared;
    private final AppStorage storage = startup.storage();
    private final Configuration configuration = startup.configuration();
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
            startup.reserve();
            settings = storage.loadSettings();
            manager = new ServerManager(storage, configuration);
        } catch (IOException e) {
            LOG.error("The application cannot start", e);
            // The user can repair the files and start again while the message is still open.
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
        releaseNotice = createReleaseNotice(
                configuration, background, settings.checkReleases(),
                enabled -> saveOrShowError(settings.withCheckReleases(enabled))
        );
        themes = createThemes(settings.theme());
        TitleBars.extend(stage);
        // Still shown in the task bar.
        stage.setTitle("Spawnkeeper");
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
        finishUpdate();
        checkFolders();
    }

    /**
     * Tests replace it, because a development build has no newer version.
     */
    protected ReleaseNotice createReleaseNotice(
            Configuration configuration, Background background, boolean enabled, Consumer<Boolean> save
    ) {
        return new ReleaseNotice(
                new ReleaseCheck(configuration), AppUpdater.create(configuration).orElse(null),
                ReleaseNotice.currentVersion(), background, enabled, save
        );
    }

    /**
     * After an update, deletes the old version, or tells that it is still there. Unfinished downloads are deleted too.
     */
    private void finishUpdate() {
        List<String> javaPrograms = manager.servers().stream()
                .map(server -> server.profile().javaPath())
                .filter(path -> !path.isEmpty())
                .toList();
        AppUpdater.create(configuration).ifPresent(updater -> background.run(
                () -> {
                    updater.cleanUp(javaPrograms);
                    return null;
                }, result -> {
                }, error -> LOG.error("The files of an older version were not deleted", error)
        ));
        AppUpdater.failedVersion(System.getenv(), ReleaseNotice.currentVersion())
                .ifPresent(version -> Platform.runLater(() -> controller.showFailedUpdate(version)));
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
        LOG.info("Spawnkeeper closes");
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
        prepared = Startup.prepare(AppStorage.create());
        try {
            launch(args);
        } catch (RuntimeException | Error e) {
            // Logged here, because the log file is closed when the exception leaves this method.
            LOG.error("The application failed", e);
            prepared.close();
            throw e;
        }
    }
}
