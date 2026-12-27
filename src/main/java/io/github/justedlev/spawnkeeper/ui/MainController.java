package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.download.Release;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.files.FolderOpener;
import io.github.justedlev.spawnkeeper.files.ServerArchive;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.model.Theme;
import io.github.justedlev.spawnkeeper.server.ProfileFactory;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerPorts;
import io.github.justedlev.spawnkeeper.server.ServerState;
import io.github.justedlev.spawnkeeper.update.PreparedUpdate;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class MainController {

    private static final String PROJECT = "https://github.com/justedlev/spawnkeeper";
    private static final PseudoClass COLLAPSED = PseudoClass.getPseudoClass("collapsed");

    /**
     * What has to be known before a server is started.
     *
     * @param conflict the running server with the same port, or null
     */
    private record StartCheck(ServerPorts.Conflict conflict, boolean eulaAccepted) {
    }

    private final UiContext context;
    private final Texts texts;
    // Server threads update their own state; the window reads it at a fixed rate, however much a server logs.
    private final Timeline refresh = new Timeline(new KeyFrame(Duration.millis(200), event -> refresh()));
    private final ExitSteps exit;
    private List<ServerState> shownStates = List.of();
    private List<Boolean> shownBackupProblems = List.of();
    /**
     * The server in the forms. The selection in the list can differ until the user decides about unsaved changes.
     */
    private Server shown;
    private boolean reloading;
    private UnsavedChanges unsavedChanges;
    private TextEditing editing;
    private Shortcuts shortcuts;
    /**
     * When the items of the Server menu are possible. Items that are not here are always possible.
     */
    private Map<MenuItem, Predicate<Server>> rules;
    private ServerContextMenu contextMenu;
    private boolean serversShown;
    /**
     * Servers that the user wants to start or restart, until this has begun or was canceled. Another click does nothing
     * meanwhile.
     */
    private final Set<Server> preparing = new HashSet<>();
    /**
     * Whether another window has replaced this one.
     */
    private boolean disposed;

    @FXML
    private VBox sidebar;
    @FXML
    private MFXButton serversButton;
    @FXML
    private MFXButton newServerButton;
    @FXML
    private MFXButton addExistingButton;
    @FXML
    private MFXButton fromClientButton;
    @FXML
    private ListView<Server> serverList;
    @FXML
    private MenuButton appMenu;
    @FXML
    private MenuItem saveItem;
    @FXML
    private Menu editMenu;
    @FXML
    private MenuItem undoItem;
    @FXML
    private MenuItem redoItem;
    @FXML
    private MenuItem cutItem;
    @FXML
    private MenuItem copyItem;
    @FXML
    private MenuItem pasteItem;
    @FXML
    private MenuItem selectAllItem;
    @FXML
    private MenuItem findItem;
    @FXML
    private MenuItem findNextItem;
    @FXML
    private MenuItem findPreviousItem;
    @FXML
    private Menu viewMenu;
    @FXML
    private MenuItem dashboardItem;
    @FXML
    private MenuItem serversItem;
    @FXML
    private Menu serverMenu;
    @FXML
    private MenuItem startItem;
    @FXML
    private MenuItem stopItem;
    @FXML
    private MenuItem restartItem;
    @FXML
    private MenuItem killItem;
    @FXML
    private MenuItem backupItem;
    @FXML
    private MenuItem addModsItem;
    @FXML
    private MenuItem exportItem;
    @FXML
    private MenuItem removeItem;
    @FXML
    private MenuItem deleteItem;
    @FXML
    private Menu languageMenu;
    @FXML
    private Menu themeMenu;
    @FXML
    private CheckMenuItem checkReleasesItem;
    @FXML
    private Hyperlink newVersionLink;
    @FXML
    private MFXButton updateButton;
    @FXML
    private VBox emptyPane;
    @FXML
    private VBox serverPane;
    @FXML
    private Label serverName;
    @FXML
    private Label stateLabel;
    @FXML
    private MFXButton startButton;
    @FXML
    private MFXButton stopButton;
    @FXML
    private MFXButton restartButton;
    @FXML
    private MFXButton killButton;
    @FXML
    private MFXButton deleteServerButton;
    @FXML
    private RadioButton dashboardButton;
    @FXML
    private RadioButton manageButton;
    @FXML
    private Node overview;
    @FXML
    private TabPane tabs;
    @FXML
    private Tab consoleTab;
    @FXML
    private Tab propertiesTab;
    @FXML
    private Tab settingsTab;
    @FXML
    private Tab backupsTab;
    @FXML
    private Tab modsTab;
    @FXML
    private OverviewController overviewController;
    @FXML
    private ConsoleController consoleController;
    @FXML
    private PropertiesController propertiesController;
    @FXML
    private SettingsController settingsController;
    @FXML
    private BackupsController backupsController;
    @FXML
    private ModsController modsController;

    public MainController(UiContext context) {
        this.context = context;
        this.texts = context.texts();
        this.exit = new ExitSteps(
                context.manager(), context.background(), context.dialogs(), texts, Platform::exit
        );
    }

    @FXML
    void initialize() {
        editing = new TextEditing(appMenu);
        appMenu.setOnShowing(event -> updateEditMenu());
        // A disabled item also ignores its shortcut, and the state is only known while the menu is open.
        appMenu.setOnHidden(event -> editMenu.getItems().forEach(item -> item.setDisable(false)));
        for (int i = 0; i < tabs.getTabs().size(); i++) {
            Tab tab = tabs.getTabs().get(i);
            MenuItem item = new MenuItem(tab.getText());
            item.setId(tab.getId());
            item.setAccelerator(KeyCombination.valueOf("Shortcut+" + (i + 1)));
            item.setOnAction(event -> openTab(tab));
            item.disableProperty().bind(serverPane.visibleProperty().not());
            // After the dashboard.
            viewMenu.getItems().add(i + 1, item);
        }
        dashboardItem.disableProperty().bind(serverPane.visibleProperty().not());
        serverMenu.disableProperty().bind(serverPane.visibleProperty().not());
        ToggleGroup languages = new ToggleGroup();
        Texts.languages().forEach((code, name) -> addLanguage(code, name, languages));
        ToggleGroup themes = new ToggleGroup();
        Stream.of(Theme.values()).forEach(theme -> addTheme(theme, themes));
        shortcuts = new Shortcuts(appMenu.getItems(), context.shortcuts());
        rules = Map.of(
                startItem, server -> isIdle(server) && !exit.isAccepted() && !preparing.contains(server),
                stopItem, MainController::canStop,
                restartItem, server -> canStop(server) && !preparing.contains(server),
                killItem, server -> server.process().state() == ServerState.STOPPING,
                backupItem, server -> !server.isBusy()
                        && context.background().waiting(Background.Load.FILES, server).isEmpty(),
                addModsItem, MainController::isIdle,
                exportItem, MainController::isIdle,
                removeItem, MainController::isIdle,
                deleteItem, MainController::isIdle
        );
        contextMenu = new ServerContextMenu(serverList, this::isPossible, this::leaveFor);
        contextMenu.setItems(
                serverMenu.getItems(), texts.get("menu.open"),
                viewMenu.getItems().subList(0, tabs.getTabs().size() + 1)
        );

        showNewVersion();
        serverList.setCellFactory(list -> new ServerCell(texts, contextMenu::server, () -> !serversShown));
        showServers(context.showServers());
        serverList.getSelectionModel().selectedItemProperty().addListener((property, old, server) -> select(server));
        overview.visibleProperty().bind(dashboardButton.selectedProperty());
        tabs.visibleProperty().bind(manageButton.selectedProperty());
        tabs.getSelectionModel().selectedItemProperty().addListener((property, old, tab) -> refreshOpenTab());
        tabs.visibleProperty().addListener((property, old, visible) -> refreshOpenTab());
        unsavedChanges = new UnsavedChanges(
                names -> context.dialogs().askToSave(
                        texts.get("unsaved.confirm", shown.profile().name(), String.join(", ", names))),
                form(propertiesTab, propertiesController::canSave, propertiesController::save),
                form(settingsTab, settingsController::canSave, settingsController::save)
        );
        settingsController.onSaved(this::refreshProfile);
        propertiesController.onLoaded(overviewController::showProperties);
        settingsController.setUnsavedChanges(unsavedChanges);
        settingsController.onRemoved(() -> reloadServers(null));
        emptyPane.managedProperty().bind(emptyPane.visibleProperty());
        reloadServers(null);
        // Otherwise the menu button, as the first control, would be highlighted when the window opens.
        Platform.runLater(serverList::requestFocus);
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
    }

    /**
     * Reads again what can have changed while another tab or the dashboard was shown.
     */
    private void refreshOpenTab() {
        if (isOpen(propertiesTab)) {
            propertiesController.refresh();
        } else if (isOpen(backupsTab)) {
            backupsController.refresh();
        } else if (isOpen(modsTab)) {
            modsController.open();
        }
    }

    /**
     * Also leaves the dashboard, which hides the tabs.
     */
    private void openTab(Tab tab) {
        tabs.getSelectionModel().select(tab);
        manageButton.setSelected(true);
    }

    /**
     * A tab stays selected while the dashboard hides it. {@link Tab#isSelected} is still false when the selection model
     * reports a new tab, so it cannot be used here.
     */
    private boolean isOpen(Tab tab) {
        return tabs.isVisible() && tabs.getSelectionModel().getSelectedItem() == tab;
    }

    private void showNewVersion() {
        ReleaseNotice notice = context.releaseNotice();
        ReadOnlyObjectProperty<Release> release = notice.release();
        newVersionLink.textProperty().bind(Bindings.createStringBinding(
                () -> Optional.ofNullable(release.get())
                        .map(newest -> texts.get("sidebar.new-version", newest.version()))
                        .orElse(""), release
        ));
        newVersionLink.visibleProperty().bind(release.isNotNull());
        newVersionLink.managedProperty().bind(newVersionLink.visibleProperty());
        updateButton.visibleProperty().bind(Bindings.createBooleanBinding(
                () -> notice.updater().isPresent(), release));
        updateButton.managedProperty().bind(updateButton.visibleProperty());
        checkReleasesItem.setSelected(notice.isEnabled());
        notice.start();
    }

    private void addLanguage(String code, String name, ToggleGroup group) {
        RadioMenuItem item = new RadioMenuItem(name);
        item.setToggleGroup(group);
        item.setUserData(code);
        item.setSelected(code.equals(texts.language()));
        item.setOnAction(event -> {
            if (!code.equals(texts.language())) {
                // The menu is still handling the click, so replace the window afterwards.
                Platform.runLater(() -> changeLanguage(code, group));
            }
        });
        languageMenu.getItems().add(item);
    }

    private void changeLanguage(String code, ToggleGroup group) {
        // The new window would not know that the user has already agreed to exit.
        if (!exit.isAccepted() && unsavedChanges.canLeave()) {
            context.changeLanguage().accept(code);
        } else {
            group.getToggles().stream()
                    .filter(item -> texts.language().equals(item.getUserData()))
                    .forEach(group::selectToggle);
        }
    }

    private void addTheme(Theme theme, ToggleGroup group) {
        RadioMenuItem item = new RadioMenuItem(texts.get("theme." + theme));
        item.setToggleGroup(group);
        item.setUserData(theme);
        item.setSelected(theme == context.themes().theme());
        item.setOnAction(event -> context.themes().choose(theme));
        themeMenu.getItems().add(item);
    }

    /**
     * Stops updating this window. Called before it is replaced by one in another language. What the user has begun goes
     * on, but its result does not change this window anymore.
     */
    public void dispose() {
        disposed = true;
        refresh.stop();
        overviewController.refresh(null, false);
        consoleController.dispose();
        settingsController.dispose();
        backupsController.dispose();
        modsController.dispose();
    }

    @FXML
    void createServer() {
        // Asked first, because staying after the download would leave a new server that is not in the list.
        if (unsavedChanges.canLeave()) {
            new NewServerDialog(context).showAndWait().ifPresent(this::add);
        }
    }

    @FXML
    void importFromClient() {
        // Asked first, because the new server is shown afterwards.
        if (unsavedChanges.canLeave()) {
            new ClientImportDialog(context).showAndWait().ifPresent(this::showImported);
        }
    }

    /**
     * Shows the new server, and lets the user decide about mods that do not tell whether a server needs them.
     */
    void showImported(ClientImportDialog.Imported imported) {
        reloadServers(imported.server());
        int current = Runtime.version().feature();
        int needed = imported.javaVersion();
        if (needed > current) {
            context.dialogs().info(texts.get("create.java", needed, current, needed));
        }
        if (imported.undecided() != null && context.dialogs().confirm(
                texts.get("client.undecided"), texts.get("client.undecided.choose"), texts.get("client.undecided.later")
        )) {
            new ClientModsDialog(context, imported.server(), imported.undecided()).showAndWait();
            modsController.refresh(isOpen(modsTab));
        }
    }

    @FXML
    void importServer() {
        if (!unsavedChanges.canLeave()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(texts.get("import.title"));
        ServerFileChooser.choose(context, chooser).ifPresent(file -> {
            Path jar = file.toPath().toAbsolutePath();
            Path folder = jar.getParent().getFileName();
            add(ProfileFactory.create(folder == null ? "Minecraft" : folder.toString(), jar), false);
        });
    }

    /**
     * Imports a server that was exported to a file, unlike {@link #importServer}, which adds one from a folder.
     */
    @FXML
    void importServerFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(texts.get("import-file.choose"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(texts.get("filter.server"), "*.zip"));
        Optional.ofNullable(chooser.showOpenDialog(context.dialogs().owner()))
                .ifPresent(file -> importFrom(file.toPath()));
    }

    void importFrom(Path file) {
        context.background().run(
                () -> ServerArchive.read(file), archive -> {
                    // Asked first, because the imported server is shown afterwards.
                    if (!disposed && unsavedChanges.canLeave()) {
                        new ImportDialog(context, archive).showAndWait().ifPresent(this::reloadServers);
                    }
                }, context.dialogs()::error
        );
    }

    @FXML
    void exportServer() {
        new ExportDialog(context, selected()).showAndWait()
                .ifPresent(file -> context.dialogs().info(texts.get("export.done", file)));
    }

    @FXML
    void start() {
        Server server = selected();
        if (!preparing.add(server)) {
            return;
        }
        // Before any question, and in the background, because this can read the folders of all servers.
        context.background().run(
                () -> {
                    server.checkFolder();
                    return new StartCheck(findConflict(server), Eula.isAccepted(server.profile().directoryPath()));
                }, check -> confirmStart(server, check), error -> showFailedStart(server, error)
        );
    }

    private void confirmStart(Server server, StartCheck check) {
        if (confirmPort(server, check.conflict(), "port.start") && (check.eulaAccepted()
                || context.dialogs().acceptEula(() -> context.openDocument().accept(Eula.URL)))) {
            launch(server, !check.eulaAccepted());
        } else {
            endPreparing(server);
        }
    }

    /**
     * @param acceptEula whether the user has just agreed to it
     */
    private void launch(Server server, boolean acceptEula) {
        context.background().run(
                () -> {
                    if (acceptEula) {
                        Eula.setAccepted(server.profile().directoryPath(), true);
                    }
                    server.start();
                    return null;
                }, done -> {
                    if (isShown(server)) {
                        openTab(consoleTab);
                    }
                    endPreparing(server);
                }, error -> showFailedStart(server, error)
        );
    }

    private void showFailedStart(Server server, Throwable error) {
        // Without a refresh, which could end the application before the error is shown.
        preparing.remove(server);
        if (isShown(server)) {
            context.dialogs().error(server.profile(), error);
        } else {
            context.dialogs().errorOfOther(server.profile(), error);
        }
    }

    private void endPreparing(Server server) {
        preparing.remove(server);
        if (!disposed) {
            refresh();
        }
    }

    /**
     * Whether results for the server still belong in this window. The user can have chosen another server or language
     * while something ran in the background.
     */
    private boolean isShown(Server server) {
        return !disposed && server == shown;
    }

    @FXML
    void stop() {
        Server server = selected();
        // A restart that is not confirmed yet must not start the server again.
        preparing.remove(server);
        server.process().stop();
        refresh();
    }

    @FXML
    void restart() {
        Server server = selected();
        if (!preparing.add(server)) {
            return;
        }
        // Asked before stopping, so the server keeps running if the user cancels.
        context.background().run(
                () -> findConflict(server), conflict -> {
                    // The server can have been stopped meanwhile, also in the window that has replaced this one.
                    if (preparing.contains(server) && confirmPort(server, conflict, "port.restart")
                            && canStop(server)) {
                        server.restart();
                    }
                    endPreparing(server);
                }, error -> showFailedStart(server, error)
        );
    }

    @FXML
    void kill() {
        Server server = selected();
        if (context.dialogs().confirm(texts.get("kill.confirm", server.profile().name()), texts.get("action.kill"))) {
            preparing.remove(server);
            server.process().kill();
            refresh();
        }
    }

    @FXML
    void openFolder() {
        ServerProfile profile = selected().profile();
        context.background().run(
                () -> {
                    FolderOpener.open(profile.directoryPath(), context.configuration().folderTimeout());
                    return null;
                }, done -> {
                }, error -> context.dialogs().error(profile, error)
        );
    }

    @FXML
    void save() {
        if (isOpen(propertiesTab) && propertiesController.canSave()) {
            propertiesController.save();
        } else if (isOpen(settingsTab) && settingsController.canSave()) {
            settingsController.save();
        }
    }

    @FXML
    void undo() {
        editing.edit(TextInputControl::undo);
    }

    @FXML
    void redo() {
        editing.edit(TextInputControl::redo);
    }

    @FXML
    void cut() {
        editing.edit(TextInputControl::cut);
    }

    @FXML
    void copy() {
        if (editing.hasSelection()) {
            editing.edit(TextInputControl::copy);
        } else if (isOpen(consoleTab)) {
            consoleController.copySelection();
        }
    }

    @FXML
    void paste() {
        editing.edit(TextInputControl::paste);
    }

    @FXML
    void selectAll() {
        if (editing.field().isPresent()) {
            editing.edit(TextInputControl::selectAll);
        } else if (isOpen(consoleTab)) {
            consoleController.selectAll();
        }
    }

    @FXML
    void find() {
        if (isOpen(consoleTab)) {
            consoleController.openFind();
        }
    }

    @FXML
    void findNext() {
        if (isOpen(consoleTab)) {
            consoleController.findNext();
        }
    }

    @FXML
    void findPrevious() {
        if (isOpen(consoleTab)) {
            consoleController.findPrevious();
        }
    }

    @FXML
    void showDashboard() {
        dashboardButton.setSelected(true);
    }

    @FXML
    void toggleServers() {
        // This changes the width of the console, and ConsoleScroll keeps the place.
        showServers(!serversShown);
        context.saveShowServers().accept(serversShown);
    }

    private void showServers(boolean shown) {
        serversShown = shown;
        sidebar.pseudoClassStateChanged(COLLAPSED, !shown);
        Stream.of(newServerButton, addExistingButton, fromClientButton, newVersionLink, updateButton)
                .forEach(button -> showText(button, shown));
        String action = texts.get(shown ? "sidebar.collapse" : "sidebar.expand");
        serversItem.setText(action);
        serversButton.setAccessibleText(action);
        serversButton.getTooltip().setText(action);
        serversButton.setGraphic(new MFXFontIcon(shown ? "fas-chevron-left" : "fas-chevron-right", 14));
        serverList.refresh();
    }

    /**
     * Without its text, a button shows only its icon. Screen readers still read the text.
     */
    private static void showText(Labeled button, boolean shown) {
        button.setContentDisplay(shown ? ContentDisplay.LEFT : ContentDisplay.GRAPHIC_ONLY);
        if (shown) {
            button.setTooltip(null);
        } else {
            Tooltip tooltip = new Tooltip();
            tooltip.textProperty().bind(button.textProperty());
            button.setTooltip(tooltip);
        }
    }

    @FXML
    void backUp() {
        openTab(backupsTab);
        backupsController.create();
    }

    @FXML
    void addMods() {
        new ClientModsDialog(context, selected()).showAndWait();
        modsController.refresh(isOpen(modsTab));
    }

    @FXML
    void createScript() {
        openTab(settingsTab);
        settingsController.createScript();
    }

    @FXML
    void removeServer() {
        settingsController.remove();
    }

    @FXML
    void deleteServer() {
        openTab(settingsTab);
        settingsController.delete();
    }

    @FXML
    void minimize() {
        stage().setIconified(true);
    }

    @FXML
    void maximize() {
        stage().setMaximized(!stage().isMaximized());
    }

    @FXML
    void toggleFullScreen() {
        stage().setFullScreenExitHint(texts.get("window.full-screen.hint"));
        stage().setFullScreen(!stage().isFullScreen());
    }

    @FXML
    void openGuide() {
        context.openDocument().accept(PROJECT + "/blob/main/docs/user-guide.md");
    }

    @FXML
    void openReleases() {
        context.openDocument().accept(PROJECT + "/releases");
    }

    @FXML
    void openNewVersion() {
        openRelease(context.releaseNotice().release().get().version());
    }

    private void openRelease(String version) {
        context.openDocument().accept(PROJECT + "/releases/tag/v" + version);
    }

    /**
     * Shows what is new and downloads the new version. It is installed only after another confirmation.
     */
    @FXML
    void update() {
        Release release = context.releaseNotice().release().get();
        context.releaseNotice().updater().ifPresent(updater ->
                new UpdateDialog(context, release, updater, this::openNewVersion).showAndWait()
                        .ifPresent(update -> confirmUpdate(update, updater.needsPassword())));
    }

    private void confirmUpdate(PreparedUpdate update, boolean needsPassword) {
        boolean active = context.manager().hasActiveServers();
        String message = Stream.of(
                        Optional.of("update.confirm"),
                        Optional.of("update.confirm.servers").filter(key -> active),
                        Optional.of("update.confirm.busy")
                                .filter(key -> !active && context.manager().hasUnfinishedWork()),
                        Optional.of("exit.work-waiting").filter(key -> context.background().hasWaiting()),
                        Optional.of("update.confirm.password").filter(key -> needsPassword)
                )
                .flatMap(Optional::stream)
                .map(key -> texts.get(key, update.version()))
                .collect(Collectors.joining("\n\n"));
        if (!unsavedChanges.canLeave() || !context.dialogs().confirm(
                message, texts.get(active ? "update.stop" : "update.install")
        )) {
            discard(update);
        } else if (!active && context.manager().hasActiveServers()) {
            // An automatic restart happened while the question was open, which did not mention running servers.
            confirmUpdate(update, needsPassword);
        } else {
            closeForms();
            exit.acceptUpdate(() -> install(update));
            refresh();
        }
    }

    /**
     * Called once all servers have stopped and nothing else is running.
     */
    private void install(PreparedUpdate update) {
        context.background().run(
                update::install, restarts -> {
                    if (!restarts) {
                        context.dialogs().info(texts.get("update.restart", update.version()));
                    }
                    exit.finish();
                }, error -> {
                    discard(update);
                    exit.cancel();
                    setFormsDisabled(false);
                    showFailedUpdate(update.version(), texts.describe(error));
                }
        );
    }

    private void discard(PreparedUpdate update) {
        context.background().run(
                () -> {
                    update.discard();
                    return null;
                }, done -> {
                }, context.dialogs()::error
        );
    }

    /**
     * Tells that the application still has the old version after an update, for example because the user has closed the
     * window that asks for the password.
     */
    public void showFailedUpdate(String version) {
        showFailedUpdate(version, texts.get("update.failed.installer"));
    }

    private void showFailedUpdate(String version, String reason) {
        if (context.dialogs().confirm(
                texts.get("update.failed", version, reason), texts.get("update.release"), texts.get("action.close")
        )) {
            openRelease(version);
        }
    }

    /**
     * Tells which servers cannot be used because they have the same folder.
     *
     * @param shared the servers of each such folder
     */
    public void showSharedFolders(List<List<Server>> shared) {
        if (shared.isEmpty()) {
            return;
        }
        String folders = shared.stream()
                .map(servers -> servers.stream()
                        .map(Server::profile)
                        .map(profile -> texts.get("folder.shared.server", profile.name(), profile.directory()))
                        .collect(Collectors.joining("\n")))
                .collect(Collectors.joining("\n\n"));
        context.dialogs().info(texts.get("folder.shared", folders));
    }

    @FXML
    void changeReleaseCheck() {
        context.releaseNotice().setEnabled(checkReleasesItem.isSelected());
    }

    @FXML
    void reportProblem() {
        context.openDocument().accept(PROJECT + "/issues/new/choose");
    }

    @FXML
    void showShortcuts() {
        context.dialogs().show(texts.get("help.shortcuts"), new ShortcutsPane(context, appMenu.getItems(), shortcuts));
    }

    @FXML
    void showThirdParty() {
        context.dialogs().show(texts.get("help.third-party"), InfoPanes.thirdParty(context));
    }

    @FXML
    void about() {
        context.dialogs().show(texts.get("help.about"), InfoPanes.about(context, PROJECT, this::showThirdParty));
    }

    /**
     * Exits, after finishing backup work and stopping the running servers if the user agrees.
     */
    public void exit() {
        if ((exit.isAccepted() || unsavedChanges.canLeave()) && exit.request()) {
            // The regular refresh stops the servers and exits when everything has finished.
            closeForms();
            refresh();
        }
    }

    /**
     * Asks before a start that is likely to fail. It may still work: some programs do not use server.properties.
     *
     * @param conflict null if there is nothing to ask
     */
    private boolean confirmPort(Server server, ServerPorts.Conflict conflict, String action) {
        return conflict == null || context.dialogs().confirm(
                texts.get(
                        "port.confirm", conflict.server().profile().name(),
                        conflict.port(), server.profile().name()
                ), texts.get(action)
        );
    }

    /**
     * Reads a file of the server, so it belongs in the background. Returns null if there is no conflict.
     */
    private ServerPorts.Conflict findConflict(Server server) {
        return ServerPorts.findConflict(server, context.manager().servers()).orElse(null);
    }

    /**
     * Adds a server that was just created, and gives it a port of its own.
     */
    private void add(ServerProfile profile) {
        add(profile, true);
    }

    private void add(ServerProfile profile, boolean created) {
        context.background().run(
                () -> context.manager().add(profile), server -> {
                    if (created) {
                        assignPort(server);
                    } else {
                        showAdded(server);
                    }
                }, error -> context.dialogs().error(profile, error)
        );
    }

    private void assignPort(Server server) {
        context.background().run(
                () -> {
                    ServerPorts.assignFree(server, context.manager().servers());
                    return null;
                }, done -> showAdded(server), error -> {
                    context.dialogs().error(server.profile(), error);
                    showAdded(server);
                }
        );
    }

    private void showAdded(Server server) {
        if (disposed) {
            return;
        }
        // The list may have been loaded again meanwhile.
        if (!serverList.getItems().contains(server)) {
            serverList.getItems().add(server);
        }
        // Asks first if the user has begun to edit another server meanwhile.
        leaveFor(server);
    }

    private Stage stage() {
        return (Stage) context.dialogs().owner();
    }

    private void updateEditMenu() {
        Optional<TextInputControl> field = editing.field();
        Optional<TextInputControl> editable = field.filter(TextInputControl::isEditable);
        boolean console = serverPane.isVisible() && isOpen(consoleTab);
        undoItem.setDisable(editable.filter(TextInputControl::isUndoable).isEmpty());
        redoItem.setDisable(editable.filter(TextInputControl::isRedoable).isEmpty());
        cutItem.setDisable(editable.isEmpty() || !editing.hasSelection());
        copyItem.setDisable(!editing.hasSelection() && !(console && consoleController.hasSelection()));
        pasteItem.setDisable(editable.isEmpty() || !Clipboard.getSystemClipboard().hasString());
        selectAllItem.setDisable(field.isEmpty() && !console);
        List.of(findItem, findNextItem, findPreviousItem).forEach(item -> item.setDisable(!console));
    }

    private void updateMenu(Server server) {
        saveItem.setDisable(server == null || !(isOpen(propertiesTab) && propertiesController.canSave()
                || isOpen(settingsTab) && settingsController.canSave()));
        rules.keySet().forEach(item -> item.setDisable(server == null || !isPossible(item, server)));
        deleteServerButton.setDisable(deleteItem.isDisable());
    }

    private boolean isPossible(MenuItem item, Server server) {
        return rules.getOrDefault(item, any -> true).test(server);
    }

    private static boolean canStop(Server server) {
        ServerState state = server.process().state();
        return state == ServerState.STARTING || state == ServerState.RUNNING;
    }

    private static boolean isIdle(Server server) {
        return !server.process().state().isActive() && !server.isBusy();
    }

    private Server selected() {
        return shown;
    }

    private void select(Server server) {
        if (reloading || server == shown) {
            return;
        }
        if (propertiesController.canSave() || settingsController.canSave()) {
            // The list is still handling the click, so ask and change the selection back afterwards.
            Platform.runLater(this::leaveForSelection);
        } else {
            show(server);
        }
    }

    private void leaveForSelection() {
        Server target = serverList.getSelectionModel().getSelectedItem();
        if (target == shown) {
            return;
        }
        selectInList(shown);
        leaveFor(target);
    }

    /**
     * Shows another server, unless the user wants to keep editing this one. Returns whether it is shown.
     */
    private boolean leaveFor(Server target) {
        if (target == shown) {
            return true;
        }
        // The target can leave the list while the question is open.
        if (!unsavedChanges.canLeave() || target != null && !serverList.getItems().contains(target)) {
            return false;
        }
        show(target);
        selectInList(target);
        return true;
    }

    private void selectInList(Server server) {
        if (server == null) {
            serverList.getSelectionModel().clearSelection();
        } else {
            serverList.getSelectionModel().select(server);
        }
    }

    private UnsavedChanges.Form form(Tab tab, BooleanSupplier canSave, Runnable save) {
        // Without a server, the forms are hidden and can still have the discarded changes of a removed one.
        BooleanSupplier changed = () -> shown != null && canSave.getAsBoolean();
        return new UnsavedChanges.Form(
                tab.getText(), changed, () -> {
            // A form can only point to a wrong value while it is visible.
            Tab previous = tabs.getSelectionModel().getSelectedItem();
            boolean dashboard = dashboardButton.isSelected();
            openTab(tab);
            save.run();
            if (!changed.getAsBoolean()) {
                dashboardButton.setSelected(dashboard);
                tabs.getSelectionModel().select(previous);
            }
        }
        );
    }

    /**
     * Discards changes and prevents new ones, which would be lost when the application exits by itself.
     */
    private void closeForms() {
        if (shown != null) {
            propertiesController.show(shown, isOpen(propertiesTab));
            settingsController.show(shown);
        }
        setFormsDisabled(true);
    }

    private void setFormsDisabled(boolean disabled) {
        propertiesTab.getContent().setDisable(disabled);
        settingsTab.getContent().setDisable(disabled);
    }

    private void reloadServers(Server selection) {
        reloading = true;
        serverList.getItems().setAll(context.manager().servers());
        if (selection != null) {
            serverList.getSelectionModel().select(selection);
        } else {
            serverList.getSelectionModel().selectFirst();
        }
        reloading = false;
        show(serverList.getSelectionModel().getSelectedItem());
    }

    /**
     * Servers are added and deleted in the background, possibly after this window has replaced the one where that
     * began.
     */
    private void updateServers() {
        List<Server> servers = context.manager().servers();
        servers.stream()
                .filter(server -> !serverList.getItems().contains(server))
                .forEach(serverList.getItems()::add);
        if (servers.containsAll(serverList.getItems())) {
            return;
        }
        if (servers.contains(selected())) {
            serverList.getItems().retainAll(servers);
        } else {
            reloadServers(null);
        }
    }

    private void refreshProfile() {
        ServerProfile profile = selected().profile();
        serverName.setText(profile.name());
        serverList.refresh();
    }

    private void show(Server server) {
        shown = server;
        emptyPane.setVisible(server == null);
        serverPane.setVisible(server != null);
        if (server != null) {
            refreshProfile();
            consoleController.show(server);
            propertiesController.show(server, isOpen(propertiesTab));
            settingsController.show(server);
            backupsController.show(server);
            modsController.show(server, isOpen(modsTab));
            refresh();
        }
    }

    private void refresh() {
        if (exit.isAccepted() && exit.proceed()) {
            return;
        }
        updateServers();
        List<ServerState> states = serverList.getItems().stream().map(item -> item.process().state()).toList();
        if (!states.equals(shownStates)) {
            shownStates = states;
            serverList.refresh();
        }
        List<Boolean> backupProblems = serverList.getItems().stream()
                .map(item -> item.automaticBackups().hasProblem())
                .toList();
        if (!backupProblems.equals(shownBackupProblems)) {
            shownBackupProblems = backupProblems;
            serverList.refresh();
        }
        Server server = selected();
        updateMenu(server);
        contextMenu.refresh();
        overviewController.refresh(server, overview.isVisible());
        if (server == null) {
            return;
        }
        ServerState state = server.process().state();
        stateLabel.setText(texts.get("state." + state));
        stateLabel.getStyleClass().setAll("label", "pill", ServerCell.styleClass(state));
        boolean canStop = canStop(server);
        setShown(startButton, !state.isActive());
        setShown(stopButton, canStop);
        setShown(restartButton, canStop);
        setShown(killButton, state == ServerState.STOPPING);
        startButton.setDisable(exit.isAccepted() || server.isBusy() || preparing.contains(server));
        restartButton.setDisable(preparing.contains(server));
        consoleController.refresh();
        settingsController.refresh();
        backupsController.refreshState();
        modsController.refreshState();
    }

    private static void setShown(MFXButton button, boolean shown) {
        button.setVisible(shown);
        button.setManaged(shown);
    }
}
