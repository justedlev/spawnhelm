package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.download.ReleaseCheck;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.LogSystem;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.ui.Background;
import io.github.justedlev.spawnhelm.ui.Dialogs;
import io.github.justedlev.spawnhelm.ui.MainController;
import io.github.justedlev.spawnhelm.ui.ReleaseNotice;
import io.github.justedlev.spawnhelm.ui.Texts;
import io.github.justedlev.spawnhelm.ui.Themes;
import io.github.justedlev.spawnhelm.ui.TitleBars;
import io.github.justedlev.spawnhelm.ui.UiContext;
import io.github.justedlev.spawnhelm.update.Relaunch;
import io.github.justedlev.spawnhelm.update.Updater;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.vavr.control.Try;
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
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Slf4j
public class SpawnhelmApplication extends Application {

    /**
     * What {@link #main} has prepared, because JavaFX creates this class itself. Null in tests, which do not call it.
     */
    private static ServerRuntime prepared;

    /**
     * Independent of the window content, so a change of the language keeps the servers and their history.
     */
    private final ServerRuntime runtime;
    private final Background background;
    private MainController controller;
    private ReleaseNotice releaseNotice;
    private Updater updater;
    private Themes themes;
    private Stage stage;
    private AppStorage.Settings settings;

    public SpawnhelmApplication() {
        this(prepared == null ? new ServerRuntime(Startup.reserve(AppStorage.create())) : prepared);
    }

    SpawnhelmApplication(ServerRuntime runtime) {
        this.runtime = runtime;
        background = new Background(runtime.workers());
    }

    @Override
    public void start(Stage primaryStage) throws IOException {
        stage = primaryStage;
        try {
            settings = runtime.start();
        } catch (IOException e) {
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

        for (String style : List.of("Regular", "Bold")) {
            Font.loadFont(
                    MFXButton.class.getResourceAsStream(
                            "/io/github/palexdev/materialfx/fonts/OpenSans/OpenSans-" + style + ".ttf"),
                    13
            );
        }
        releaseNotice = new ReleaseNotice(
                new ReleaseCheck(runtime.configuration().downloads()),
                background,
                settings.checkReleases(),
                enabled -> saveOrShowError(settings.withCheckReleases(enabled))
        );
        updater = Updater.create(runtime.configuration().downloads());
        themes = createThemes(settings.theme());
        TitleBars.extend(stage);
        // Still shown in the task bar.
        stage.setTitle("Spawnhelm");
        stage.getIcons().add(new Image(Objects.requireNonNull(getClass().getResourceAsStream("/gui/assets/icon.png"))));
        stage.setMinWidth(980);
        stage.setMinHeight(600);
        stage.setOnCloseRequest(event -> {
            event.consume();
            controller.exit();
        });
        show(settings.language());
        stage.show();
        checkFolders();
        deleteOldVersions();
        Relaunch.failedVersion(arguments()).ifPresent(version -> Platform.runLater(
                () -> controller.showFailedUpdate(version)
        ));
    }

    /**
     * Empty if a test has created this class, because JavaFX does not know it then.
     */
    private List<String> arguments() {
        return Optional.ofNullable(getParameters())
                .map(Parameters::getRaw)
                .orElse(List.of());
    }

    /**
     * Not before the window opens, so that the old version is still there if this one cannot start.
     */
    private void deleteOldVersions() {
        background.run(
                () -> {
                    updater.deleteOldVersions(runtime.manager().servers().stream()
                            .map(server -> server.profile().javaPath())
                            .filter(path -> !path.isEmpty())
                            .map(Path::of)
                            .toList());
                    return null;
                },
                done -> {
                },
                error -> LOG.warn("The files of an old version were not deleted", error)
        );
    }

    /**
     * Not before the window opens, because a drive that is not connected can take long to answer.
     */
    private void checkFolders() {
        background.run(
                runtime.manager()::findSharedFolders,
                shared -> controller.showSharedFolders(shared),
                error -> LOG.error("The folders of the servers were not compared", error)
        );
    }

    /**
     * The language and the theme for errors that appear before the settings are loaded.
     */
    private AppStorage.Settings savedSettings() {
        return Try.of(runtime.storage()::loadSettings)
                .recover(
                        IOException.class,
                        e -> new AppStorage.Settings("en", Map.of(), true, Theme.DARK, true, true, true, null)
                )
                .get();
    }

    private Themes createThemes(Theme theme) {
        return new Themes(
                theme,
                Platform.getPreferences().colorSchemeProperty(),
                chosen -> saveOrShowError(settings.withTheme(chosen))
        );
    }

    private void show(String language) throws IOException {
        if (controller != null) {
            controller.dispose();
        }
        Texts texts = new Texts(language);
        Configuration configuration = runtime.configuration();
        UiContext context = new UiContext(
                configuration.downloads(),
                configuration.servers(),
                configuration.folderTimeout(),
                runtime.manager(),
                runtime.backups(),
                runtime.storage().serversDirectory(),
                runtime.catalog(),
                runtime.mods(),
                runtime.modSources(),
                this::changeModSources,
                background,
                texts,
                new Dialogs(stage, texts, themes),
                uri -> getHostServices().showDocument(uri),
                this::changeLanguage,
                settings.shortcuts(),
                shortcuts -> saveOrShowError(settings.withShortcuts(shortcuts)),
                settings.wrapLines(),
                wrap -> saveOrShowError(settings.withWrapLines(wrap)),
                settings.showPlayers(),
                show -> saveOrShowError(settings.withShowPlayers(show)),
                settings.showServers(),
                show -> saveOrShowError(settings.withShowServers(show)),
                themes,
                releaseNotice,
                updater,
                runtime.isUnprotected()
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

    /**
     * Uses the sources only after they are saved, so that they are the same after a restart.
     */
    private boolean changeModSources(List<ModSource> sources) {
        try {
            save(settings.withModSources(sources));
        } catch (IOException e) {
            new Dialogs(stage, new Texts(settings.language()), themes).error(e);
            return false;
        }
        runtime.modSources().enable(sources);
        return true;
    }

    private void saveOrShowError(AppStorage.Settings changed) {
        try {
            save(changed);
        } catch (IOException e) {
            new Dialogs(stage, new Texts(settings.language()), themes).error(e);
        }
    }

    private void save(AppStorage.Settings changed) throws IOException {
        runtime.storage().saveSettings(changed);
        settings = changed;
    }

    /**
     * Only begins the shutdown of the servers, so that the window closes at once. {@link #main} waits for it.
     */
    @Override
    public void stop() {
        if (themes != null) {
            themes.close();
        }
        if (controller != null) {
            controller.dispose();
        }
        runtime.requestStop();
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
        Startup startup = Startup.reserve(AppStorage.create());
        // Before JavaFX, so that its failures are in the file too.
        startup.startLog();
        prepared = new ServerRuntime(startup);
        launch(args);
        // Not if JavaFX fails, because the exception is only logged when it leaves this method. The end of the process
        // then releases the data, after the shutdown hook has stopped the servers.
        prepared.close();
    }
}
