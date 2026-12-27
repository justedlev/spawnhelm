package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.mods.catalog.ClientSync;
import io.github.justedlev.spawnkeeper.mods.catalog.InstallPlan;
import io.github.justedlev.spawnkeeper.mods.catalog.InstalledMod;
import io.github.justedlev.spawnkeeper.mods.catalog.ModVersion;
import io.github.justedlev.spawnkeeper.mods.catalog.ServerMods;
import io.github.justedlev.spawnkeeper.mods.catalog.ServerMods.Overview;
import io.github.justedlev.spawnkeeper.mods.local.ClientFolder;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.github.palexdev.materialfx.controls.MFXProgressBar;
import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class ModsController {

    private final UiContext context;
    private final Texts texts;
    private Server server;
    /**
     * What is shown, or null while it is loading or if mods are not supported.
     */
    private Overview overview;
    private boolean loaded;
    /**
     * The work that the progress belongs to, or null.
     */
    private Background.Task work;
    /**
     * What the work does. Empty if there is none.
     */
    private String message = "";
    private boolean idle = true;
    private boolean changing;
    private File lastClientFolder;

    @FXML
    private MFXButton addButton;
    @FXML
    private MFXButton updateButton;
    @FXML
    private MFXButton reloadButton;
    @FXML
    private MFXButton syncButton;
    @FXML
    private Label status;
    @FXML
    private Label notice;
    @FXML
    private HBox progressRow;
    @FXML
    private MFXProgressBar progress;
    @FXML
    private ListView<InstalledMod> modList;

    public ModsController(UiContext context) {
        this.context = context;
        this.texts = context.texts();
    }

    @FXML
    void initialize() {
        for (Node node : List.of(status, notice, progressRow)) {
            node.managedProperty().bind(node.visibleProperty());
        }
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        progressRow.setVisible(false);
        showNotice("");
        modList.setPlaceholder(new Label());
        modList.setCellFactory(list -> new ModCell());
    }

    /**
     * @param visible whether the tab is open. Otherwise, the mods are loaded when it is opened.
     */
    void show(Server newServer, boolean visible) {
        if (server == newServer && loaded) {
            return;
        }
        if (changing) {
            // An installation goes on when another server is selected.
            finish();
        } else {
            cancelWork();
        }
        server = newServer;
        overview = null;
        loaded = false;
        modList.getItems().clear();
        status.setText("");
        showNotice("");
        if (visible) {
            open();
        }
        refreshState();
    }

    /**
     * Loads the mods when the tab is opened.
     */
    void open() {
        if (server != null && !loaded && idle) {
            reload();
        }
    }

    /**
     * Shows the mods again after they were changed elsewhere, now or when the tab is opened.
     */
    void refresh(boolean visible) {
        loaded = false;
        if (visible) {
            open();
        }
    }

    void refreshState() {
        if (server == null) {
            return;
        }
        boolean active = server.process().state().isActive();
        // Possibly from before another server was selected or the language was changed.
        boolean waiting = waiting().isPresent();
        boolean working = !idle || waiting;
        boolean blocked = working || overview == null || active || server.isBusy();
        // Without the catalog, an installed mod could be added a second time.
        addButton.setDisable(blocked || overview.problem() != null);
        updateButton.setDisable(blocked || overview.updates().isEmpty());
        reloadButton.setDisable(working);
        syncButton.setDisable(working || overview == null || overview.problem() != null || overview.mods().isEmpty());
        // The buttons in the rows cannot be seen in this state, so they do not have to be updated one by one.
        boolean wasDisabled = modList.getProperties().containsKey("blocked");
        if (blocked != wasDisabled) {
            if (blocked) {
                modList.getProperties().put("blocked", true);
            } else {
                modList.getProperties().remove("blocked");
            }
            modList.refresh();
        }
        progressRow.setVisible(working);
        progress.setVisible(!waiting);
        if (waiting) {
            status.setText(texts.get("work.waiting"));
        } else if (!idle) {
            status.setText(message);
        } else {
            status.setText(active && overview != null ? texts.get("catalog.stop-first") : "");
        }
    }

    private Optional<Background.Task> waiting() {
        return context.background().waiting(Background.Load.DOWNLOADS, server);
    }

    /**
     * Stops reading, and ignores this view from now on. Mods that are being changed go on, and errors are still shown.
     */
    void dispose() {
        if (!changing) {
            cancelWork();
        }
        finish();
        server = null;
    }

    @FXML
    void reload() {
        Server target = server;
        loaded = true;
        overview = null;
        run(
                "catalog.loading", () -> context.mods().load(target), this::showOverview, error -> {
                    modList.getItems().clear();
                    ((Label) modList.getPlaceholder()).setText("");
                    showNotice(texts.describe(target.profile(), error));
                }
        );
    }

    private void showOverview(Overview result) {
        overview = result;
        ((Label) modList.getPlaceholder()).setText(texts.get("catalog.none"));
        modList.getItems().setAll(result.mods());
        showNotice(result.problem() == null ? "" : texts.get(
                "catalog.offline", texts.describe(server.profile(), result.problem())
        ));
    }

    @FXML
    void add() {
        Overview current = overview;
        new ModSearchDialog(context, current).showAndWait().ifPresent(selected ->
                plan(() -> context.mods().planInstall(current, selected)));
    }

    @FXML
    void updateAll() {
        update(overview.mods().stream().filter(mod -> overview.update(mod).isPresent()).toList());
    }

    private void update(List<InstalledMod> selected) {
        Overview current = overview;
        plan(() -> context.mods().planUpdate(current, selected));
    }

    private void plan(Callable<InstallPlan> planning) {
        run(
                "catalog.checking", planning, plan -> {
                    // The window keeps updating behind the dialog, so the user could select another server only before it.
                    Server target = server;
                    if (context.dialogs().confirm(
                            texts.get("catalog.confirm.title"), new InstallPlanPane(texts, plan),
                            texts.get("catalog.confirm.action"), new SimpleBooleanProperty(false)
                    )) {
                        change(
                                "catalog.installing", Background.Load.DOWNLOADS, () -> {
                                    context.mods().apply(target, plan, this::showProgress);
                                    return null;
                                }, result -> {
                                }
                        );
                    }
                }, error -> context.dialogs().error(server.profile(), error)
        );
    }

    private void showProgress(double value) {
        Platform.runLater(() -> progress.setProgress(value));
    }

    /**
     * Copies mods to a client. This only reads the server, so it can be running.
     */
    @FXML
    void sync() {
        run(
                "catalog.sync.searching", ClientFolder::suggestions, found -> {
                    if (found.isEmpty()) {
                        chooseClient();
                        return;
                    }
                    ContextMenu menu = new ContextMenu();
                    for (Path client : found) {
                        MenuItem item = new MenuItem(client.toString());
                        item.setMnemonicParsing(false);
                        item.setOnAction(event -> sync(client));
                        menu.getItems().add(item);
                    }
                    MenuItem other = new MenuItem(texts.get("action.browse"));
                    other.setOnAction(event -> chooseClient());
                    menu.getItems().addAll(new SeparatorMenuItem(), other);
                    menu.show(syncButton, Side.BOTTOM, 0, 4);
                }, error -> chooseClient()
        );
    }

    private void chooseClient() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(texts.get("catalog.sync.choose"));
        if (lastClientFolder != null && lastClientFolder.isDirectory()) {
            chooser.setInitialDirectory(lastClientFolder);
        }
        File chosen = chooser.showDialog(context.dialogs().owner());
        if (chosen != null) {
            lastClientFolder = chosen;
            sync(chosen.toPath());
        }
    }

    void sync(Path folder) {
        Server target = server;
        ClientSync service = context.mods().clientSync();
        run(
                "catalog.sync.checking", () -> service.plan(target, folder), plan -> {
                    SyncPlanPane pane = new SyncPlanPane(texts, plan);
                    if (context.dialogs().confirm(
                            texts.get("catalog.sync.title"), pane, texts.get("catalog.sync.action"),
                            pane.emptyProperty()
                    )) {
                        List<ClientSync.Item> chosen = pane.chosen();
                        change(
                                "catalog.sync.running", Background.Load.DOWNLOADS,
                                () -> service.apply(target, plan, chosen, this::showProgress),
                                kept -> context.dialogs().info(
                                        kept.map(moved -> texts.get("catalog.sync.done.replaced", chosen.size(), moved))
                                                .orElseGet(() -> texts.get("catalog.sync.done", chosen.size())))
                        );
                    }
                }, error -> context.dialogs().error(target.profile(), error)
        );
    }

    private void remove(InstalledMod mod) {
        Server target = server;
        List<InstalledMod> dependents = ServerMods.dependents(overview, mod);
        String file = mod.entry().fileName();
        String message = dependents.isEmpty() ? texts.get("catalog.remove.confirm", mod.title(), file)
                : texts.get(
                "catalog.remove.needed", mod.title(), file,
                dependents.stream().map(InstalledMod::title).distinct().collect(Collectors.joining(", "))
        );
        if (context.dialogs().confirm(message, texts.get("catalog.remove"))) {
            change(
                    "catalog.removing", Background.Load.LIGHT, () -> {
                        context.mods().remove(target, mod);
                        return null;
                    }, result -> {
                    }
            );
        }
    }

    /**
     * Changes the mods and shows the result, also after an error or a cancellation, because the folder may have
     * changed.
     */
    private <T> void change(String messageKey, Background.Load load, Callable<T> change, Consumer<T> onSuccess) {
        Server target = server;
        Background.Task[] started = new Background.Task[1];
        started[0] = context.background().run(
                load, target, change, result -> {
                    changed(target, started[0]);
                    onSuccess.accept(result);
                }, error -> {
                    changed(target, started[0]);
                    context.dialogs().error(target.profile(), error);
                }
        );
        started[0].onCanceled(() -> changed(target, started[0]));
        start(messageKey, started[0]);
        changing = true;
    }

    private void changed(Server target, Background.Task ended) {
        boolean current = work == ended;
        if (current) {
            finish();
        }
        // After a cancellation, or if another server was shown meanwhile, the task is not the current one.
        if (current || server == target && idle && loaded) {
            reload();
        }
        refreshState();
    }

    /**
     * Runs a task that only reads. Nothing follows after a cancellation.
     */
    private <T> void run(String messageKey, Callable<T> task, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        start(
                messageKey, context.background().run(
                        task, result -> {
                            finish();
                            onSuccess.accept(result);
                            refreshState();
                        }, error -> {
                            finish();
                            onError.accept(error);
                            refreshState();
                        }
                )
        );
    }

    private void start(String messageKey, Background.Task started) {
        idle = false;
        work = started;
        message = texts.get(messageKey);
        progress.setProgress(MFXProgressBar.INDETERMINATE_PROGRESS);
        refreshState();
    }

    private void finish() {
        work = null;
        idle = true;
        changing = false;
        message = "";
        status.setText("");
        progressRow.setVisible(false);
    }

    @FXML
    void cancel() {
        // Work that has been waiting since another server was shown is not the current one.
        waiting().filter(task -> task != work).ifPresentOrElse(Background.Task::cancel, this::cancelWork);
        refreshState();
    }

    private void cancelWork() {
        if (work != null) {
            work.cancel();
            finish();
            loaded = overview != null;
            if (!loaded) {
                showNotice(texts.get("catalog.cancelled"));
            }
        }
    }

    private void showNotice(String text) {
        notice.setText(text);
        notice.setVisible(!text.isEmpty());
    }

    private final class ModCell extends ListCell<InstalledMod> {

        private final Label title = new Label();
        private final Label details = new Label();
        private final MFXButton update = button("fas-circle-up", "catalog.update");
        private final MFXButton page = button("fas-arrow-up-right-from-square", "catalog.page");
        private final MFXButton remove = button("fas-trash", "catalog.remove");
        private final HBox content;

        private ModCell() {
            title.getStyleClass().add("section");
            details.getStyleClass().add("caption");
            VBox text = new VBox(title, details);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            content = new HBox(8, new MFXFontIcon("fas-puzzle-piece", 14), text, update, page, remove);
            content.setAlignment(Pos.CENTER_LEFT);
            // Long names are shortened instead of adding a scroll bar.
            setPrefWidth(0);
            update.setOnAction(event -> update(List.of(getItem())));
            page.setOnAction(event -> context.openDocument().accept(
                    "https://modrinth.com/mod/" + getItem().version().projectId()));
            remove.setOnAction(event -> remove(getItem()));
        }

        private MFXButton button(String icon, String key) {
            MFXButton button = new MFXButton("");
            button.setGraphic(new MFXFontIcon(icon, 14));
            button.setAccessibleText(texts.get(key));
            button.setTooltip(new Tooltip(texts.get(key)));
            button.setMinWidth(USE_PREF_SIZE);
            return button;
        }

        @Override
        protected void updateItem(InstalledMod mod, boolean empty) {
            super.updateItem(mod, empty);
            setGraphic(empty ? null : content);
            if (empty) {
                return;
            }
            Optional<ModVersion> newer = Optional.ofNullable(overview).flatMap(shown -> shown.update(mod));
            boolean blocked = modList.getProperties().containsKey("blocked");
            title.setText(mod.title());
            if (mod.isKnown()) {
                details.setText(newer.map(ModVersion::number)
                        .map(number -> texts.get("catalog.update.available", mod.version().number(), number))
                        .orElseGet(() -> mod.version().number() + "  \u00b7  "
                                + texts.get("catalog.client." + mod.version().side().clientNeed())));
            } else {
                details.setText(texts.get("catalog.unknown", mod.entry().fileName()));
            }
            update.setVisible(newer.isPresent());
            update.setManaged(newer.isPresent());
            update.setDisable(blocked);
            page.setVisible(mod.isKnown());
            page.setManaged(mod.isKnown());
            remove.setDisable(blocked);
        }
    }
}
