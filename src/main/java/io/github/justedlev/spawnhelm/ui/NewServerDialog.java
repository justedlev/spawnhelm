package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Download;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import io.github.justedlev.spawnhelm.files.NewProfile;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.github.palexdev.materialfx.controls.MFXProgressBar;
import io.github.palexdev.materialfx.controls.MFXTextField;
import io.github.palexdev.materialfx.controls.MFXToggleButton;
import io.github.palexdev.materialfx.enums.FloatMode;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.DirectoryChooser;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Future;

/**
 * Downloads a server into a new directory, and installs it there if it needs that.
 */
@Slf4j
final class NewServerDialog extends Dialog<ServerProfile> {

    private final UiContext context;
    private final Texts texts;
    private final MFXTextField name = new MFXTextField("Survival");
    private final ComboBox<ServerType> type = new ComboBox<>();
    private final ComboBox<Version> version = new ComboBox<>();
    private final BuildChoice builds;
    private final MFXToggleButton snapshots = new MFXToggleButton();
    private final Label note = new Label();
    private final MFXTextField location = new MFXTextField();
    private final MFXButton browse = new MFXButton();
    private final MFXProgressBar progress = new MFXProgressBar();
    private final Label status = new Label();
    private final ButtonType createType;
    private final Button createButton;
    private List<Version> versions = List.of();
    private Future<?> work;
    private boolean busy;
    private boolean filling;

    NewServerDialog(UiContext context) {
        this.context = context;
        this.texts = context.texts();
        builds = new BuildChoice(context, this::showBuilds);
        location.setText(context.serversDirectory().toString());
        createType = new ButtonType(texts.get("create.button"), ButtonBar.ButtonData.OK_DONE);
        setTitle(texts.get("create.title"));
        setHeaderText(null);
        getDialogPane().setContent(content());
        getDialogPane().getButtonTypes().setAll(
                createType,
                new ButtonType(texts.get("action.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE)
        );
        context.dialogs().style(this);
        createButton = (Button) getDialogPane().lookupButton(createType);
        createButton.getStyleClass().add("primary");
        createButton.addEventFilter(
                ActionEvent.ACTION,
                event -> {
                    // The dialog stays open until the download finishes.
                    event.consume();
                    create();
                }
        );
        // Only a finished download sets a result. Without a converter, canceling would return the button itself.
        setResultConverter(button -> null);
        setOnHidden(event -> {
            work.cancel(true);
            builds.cancel();
        });
        loadVersions();
    }

    private Node content() {
        for (MFXTextField field : List.of(name, location)) {
            field.setFloatMode(FloatMode.DISABLED);
            field.setMaxWidth(Double.MAX_VALUE);
        }
        type.getItems().setAll(ServerType.values());
        type.getSelectionModel().selectFirst();
        type.setConverter(new DisplayConverter<>(item -> texts.get(item.key("create.type"))));
        type.setMaxWidth(Double.MAX_VALUE);
        type.setOnAction(event -> {
            snapshots.setSelected(false);
            builds.setUnstable(false);
            loadVersions();
            // The notes have different lengths.
            getDialogPane().getScene().getWindow().sizeToScene();
        });
        version.setConverter(new DisplayConverter<>(Version::id));
        version.setMaxWidth(Double.MAX_VALUE);
        version.valueProperty().addListener((property, old, chosen) -> chooseVersion());
        note.setWrapText(true);
        // A wider note would cut off the longest Russian label.
        note.setMaxWidth(360);
        snapshots.setOnAction(event -> {
            builds.setUnstable(snapshots.isSelected());
            showVersions();
        });
        browse.setText(texts.get("action.browse"));
        browse.setOnAction(event -> chooseLocation());
        progress.setMaxWidth(Double.MAX_VALUE);
        status.setWrapText(true);
        status.setMaxWidth(430);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPrefWidth(520);
        HBox.setHgrow(location, Priority.ALWAYS);
        grid.addRow(0, new Label(texts.get("create.name")), name);
        grid.addRow(1, new Label(texts.get("create.type")), type);
        grid.add(note, 1, 2);
        grid.addRow(3, new Label(texts.get("create.version")), version);
        grid.addRow(4, builds.label(), builds.box());
        grid.add(snapshots, 1, 5);
        grid.addRow(6, new Label(texts.get("create.location")), new HBox(8, location, browse));
        grid.add(progress, 0, 7, 2, 1);
        grid.add(status, 0, 8, 2, 1);
        GridPane.setHgrow(name, Priority.ALWAYS);
        return grid;
    }

    private ServerSource source() {
        return type.getValue().source(context);
    }

    private void loadVersions() {
        // Versions of another type must not stay selectable if loading fails.
        versions = List.of();
        showVersions();
        note.setText(texts.get(type.getValue().key("create.note")));
        snapshots.setText(texts.get(type.getValue().key("create.unstable")));
        setBusy(true, texts.get("create.loading"));
        work = context.background().run(
                source()::versions,
                loaded -> {
                    versions = loaded;
                    setBusy(false, "");
                    showVersions();
                },
                this::fail
        );
    }

    /**
     * Keeps the chosen version if it is still in the list, because the switch also shows more of its builds.
     */
    private void showVersions() {
        Version chosen = version.getValue();
        List<Version> shown = versions.stream().filter(item -> snapshots.isSelected() || item.stable()).toList();
        filling = true;
        version.getItems().setAll(shown);
        version.setValue(shown.stream()
                .filter(item -> item.equals(chosen))
                .findFirst()
                .or(() -> shown.stream().findFirst())
                .orElse(null));
        filling = false;
        chooseVersion();
    }

    private void chooseVersion() {
        if (!filling) {
            builds.show(type.getValue(), version.getValue(), "");
        }
    }

    /**
     * Shows whether the builds are loading. The user can choose another type or version meanwhile.
     */
    private void showBuilds() {
        if (busy) {
            return;
        }
        if (builds.error().isPresent()) {
            fail(builds.error().get());
            return;
        }
        setBusy(false, builds.isLoading() ? texts.get("create.build.loading")
                : version.getValue() == null ? texts.get("error.version.empty") : "");
        progress.setVisible(builds.isLoading());
        createButton.setDisable(!builds.isReady());
    }

    private void chooseLocation() {
        DirectoryChooser chooser = new DirectoryChooser();
        File directory = chooser.showDialog(getDialogPane().getScene().getWindow());
        if (directory != null) {
            location.setText(directory.getPath());
        }
    }

    private void create() {
        if (versions.isEmpty()) {
            loadVersions();
            return;
        }
        if (builds.error().isPresent()) {
            builds.load();
            return;
        }
        String serverName = name.getText().trim();
        Version selected = version.getValue();
        Build build = builds.value();
        Path directory;
        try {
            directory = directory(serverName, selected);
        } catch (UserException e) {
            status.setText(texts.describe(e));
            return;
        }
        setBusy(true, texts.get("create.downloading"));
        progress.setProgress(0);
        ServerSource source = source();
        ServerType selectedType = type.getValue();
        work = context.background().runHeavy(
                () -> {
                    ServerFolder.checkFree(directory);
                    Download download = source.download(selected, build, directory, new DownloadProgress());
                    LOG.info(
                            "Created the files of a new {} server, Minecraft {}, build: {}",
                            selectedType,
                            selected.id(),
                            build == null ? "-" : build.id()
                    );
                    return download;
                },
                this::showWaiting,
                download -> finish(serverName, download),
                this::fail,
                () -> {
                    // Only closing the dialog cancels it.
                }
        );
    }

    private void showWaiting(boolean waiting) {
        progress.setVisible(!waiting);
        status.setText(texts.get(waiting ? "work.waiting" : "create.downloading"));
    }

    private Path directory(String serverName, Version selected) throws UserException {
        if (selected == null) {
            throw new UserException("error.version.empty");
        }
        return ServerFolder.choose(serverName, location.getText());
    }

    private void finish(String serverName, Download download) {
        if (!isShowing()) {
            return;
        }
        setResult(NewProfile.create(serverName, download.jar()));
        close();
        int current = Runtime.version().feature();
        if (download.javaVersion() > current) {
            context.dialogs().info(texts.get("create.java", download.javaVersion(), current, download.javaVersion()));
        }
    }

    private void fail(Throwable error) {
        setBusy(false, texts.describe(error));
        // The button repeats the step that failed: loading the versions or downloading the server.
        createButton.setText(texts.get("create.retry"));
        if (isShowing()) {
            // Make room for a message with several lines.
            getDialogPane().getScene().getWindow().sizeToScene();
        }
    }

    private void setBusy(boolean busy, String message) {
        this.busy = busy;
        progress.setProgress(MFXProgressBar.INDETERMINATE_PROGRESS);
        progress.setVisible(busy);
        status.setText(message);
        for (Node node : List.of(name, type, version, snapshots, location, browse)) {
            node.setDisable(busy);
        }
        // The list of builds is also disabled while it is empty.
        builds.box().setDisable(busy || builds.box().getItems().isEmpty());
        createButton.setDisable(busy);
        createButton.setText(createType.getText());
    }

    private final class DownloadProgress implements ServerSource.Progress {

        @Override
        public void accept(double share) {
            Platform.runLater(() -> progress.setProgress(share));
        }

        @Override
        public void installing() {
            Platform.runLater(() -> setBusy(true, texts.get("create.installing")));
        }
    }
}
