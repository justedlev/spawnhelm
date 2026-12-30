package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.PropertyRules;
import io.github.justedlev.spawnhelm.files.ServerLayout;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.github.palexdev.materialfx.controls.MFXPasswordField;
import io.github.palexdev.materialfx.controls.MFXScrollPane;
import io.github.palexdev.materialfx.controls.MFXTextField;
import io.github.palexdev.materialfx.controls.MFXToggleButton;
import io.github.palexdev.materialfx.enums.FloatMode;
import javafx.beans.property.Property;
import javafx.fxml.FXML;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * Edits {@code server.properties}.
 */
public class PropertiesController {

    /**
     * Main settings with the defaults the server uses when they are missing.
     */
    private static final Map<String, String> COMMON = new LinkedHashMap<>();

    static {
        COMMON.put("motd", "A Minecraft Server");
        COMMON.put("gamemode", "survival");
        COMMON.put("difficulty", "easy");
        COMMON.put("max-players", "20");
        COMMON.put("server-port", "25565");
        COMMON.put("view-distance", "10");
        COMMON.put("level-name", "world");
        COMMON.put("level-seed", "");
        COMMON.put("online-mode", "true");
        COMMON.put("white-list", "false");
    }

    private static final Map<String, List<String>> CHOICES = Map.of(
            "gamemode",
            List.of("survival", "creative", "adventure", "spectator"),
            "difficulty",
            List.of("peaceful", "easy", "normal", "hard")
    );

    private final UiContext context;
    private final Texts texts;
    /**
     * What the user has changed since the form was built or since saving began.
     */
    private final Map<String, String> changes = new LinkedHashMap<>();
    /**
     * The value of each setting without these changes. While changes are being saved, they are already here.
     */
    private final Map<String, String> originals = new LinkedHashMap<>();
    /**
     * The editor of each setting, followed by an explanation if its value is wrong.
     */
    private final Map<String, VBox> cells = new LinkedHashMap<>();
    /**
     * The values the form was built from, or null if there is no form or if it was saved since then.
     */
    private Map<String, String> displayed;
    private Server server;
    private PropertiesIO io = new PropertiesIO();
    /**
     * The only reading whose result still matters, or null.
     */
    private Future<?> reading;
    /**
     * Whether the file has to be read once more after that.
     */
    private boolean readAgain;
    /**
     * Whether the form is needed when the reading has ended.
     */
    private boolean formNeeded;
    /**
     * The changes of this form that are being saved, or null.
     */
    private Saving saving;
    private Consumer<Map<String, String>> onLoaded = values -> {
    };

    @FXML
    private MFXTextField filter;
    @FXML
    private Label status;
    @FXML
    private MFXButton reloadButton;
    @FXML
    private MFXButton saveButton;
    @FXML
    private Label newFileHint;
    @FXML
    private MFXScrollPane scroll;
    @FXML
    private VBox rows;

    /**
     * Changes on their way to the file.
     *
     * @param sent      as the user has typed them
     * @param originals the values without them
     * @param onEnd     receive whether saving has succeeded
     */
    private record Saving(
            Server server,
            Map<String, String> sent,
            Map<String, String> originals,
            List<Consumer<Boolean>> onEnd
    ) {

        private void end(boolean saved) {
            onEnd.forEach(action -> action.accept(saved));
        }
    }

    public PropertiesController(UiContext context) {
        this.context = context;
        this.texts = context.texts();
    }

    @FXML
    void initialize() {
        newFileHint.managedProperty().bind(newFileHint.visibleProperty());
        filter.textProperty().addListener((property, old, text) -> applyFilter());
    }

    /**
     * Sets the action that receives the values every time the file is read, and null while those of another server are
     * not known yet.
     */
    void onLoaded(Consumer<Map<String, String>> action) {
        onLoaded = action;
    }

    /**
     * Shows another server. If the tab is not visible, {@link #refresh} builds the form when it opens.
     */
    void show(Server newServer, boolean visible) {
        if (newServer != server) {
            onLoaded.accept(null);
        }
        server = newServer;
        stopReading();
        // Saving continues, but its result does not belong to this form anymore.
        saving = null;
        filter.clear();
        clear();
        formNeeded = visible;
        load();
    }

    /**
     * Reads the file again unless that would discard edits.
     */
    void refresh() {
        if (server != null && changes.isEmpty() && !isSaving()) {
            formNeeded = true;
            load();
        }
    }

    @FXML
    void reload() {
        clear();
        formNeeded = true;
        load();
    }

    /**
     * Stops updating this form, because another window content replaces it.
     */
    void dispose() {
        stopReading();
    }

    private void clear() {
        changes.clear();
        rows.getChildren().clear();
        cells.clear();
        originals.clear();
        displayed = null;
    }

    /**
     * Reads the file in the background. Only one reading runs at once, however often the user opens the tab while the
     * drive does not answer.
     */
    private void load() {
        if (cells.isEmpty()) {
            updateStatus(texts.get("properties.loading"));
        }
        if (reading != null) {
            readAgain = true;
            return;
        }
        Path file = file();
        reading = context.background().run(() -> io.read(file), this::showContent, this::showReadError);
        if (reading.isCancelled()) {
            showReadError(new UserException("error.closing"));
        }
    }

    private void stopReading() {
        if (reading != null) {
            reading.cancel(true);
            reading = null;
        }
        readAgain = false;
    }

    /**
     * Builds the form if it is needed and does not show these values yet. Edits that the user has made meanwhile are
     * more important than the file.
     */
    private void showContent(PropertiesIO.Content content) {
        reading = null;
        newFileHint.setVisible(!content.exists());
        onLoaded.accept(content.values());
        // The message about a saved file stays while the form follows it.
        boolean afterSaving = displayed == null && !cells.isEmpty();
        if (!afterSaving) {
            updateStatus("");
        }
        if (formNeeded && changes.isEmpty() && !content.values().equals(displayed)) {
            build(content.values());
        }
        loadAgain();
    }

    private void showReadError(Throwable error) {
        reading = null;
        if (changes.isEmpty()) {
            clear();
            newFileHint.setVisible(false);
            updateStatus(texts.describe(error));
        }
        loadAgain();
    }

    private void loadAgain() {
        if (readAgain) {
            readAgain = false;
            load();
        }
    }

    private void build(Map<String, String> values) {
        clear();
        VBox common = section("properties.common");
        COMMON.forEach((key, fallback) -> common.getChildren().add(
                row(key, texts.get("property." + key), values.getOrDefault(key, fallback))));
        Map<String, String> other = new TreeMap<>(values);
        other.keySet().removeAll(COMMON.keySet());
        if (!other.isEmpty()) {
            VBox section = section("properties.other");
            other.forEach((key, value) -> section.getChildren().add(row(key, null, value)));
        }
        displayed = values;
        applyFilter();
    }

    boolean canSave() {
        return !saveButton.isDisabled();
    }

    boolean isSaving() {
        return saving != null;
    }

    @FXML
    void save() {
        saveAndReport(saved -> {
        });
    }

    /**
     * Saves the changes in the background. If they are already being saved, only waits for that.
     *
     * @param onEnd receives whether saving has succeeded, always and only once
     */
    void saveAndReport(Consumer<Boolean> onEnd) {
        if (isSaving()) {
            saving.onEnd().add(onEnd);
            return;
        }
        check().ifPresentOrElse(checked -> write(checked, onEnd), () -> onEnd.accept(false));
    }

    private void write(Map<String, String> checked, Consumer<Boolean> onEnd) {
        // It could return the values from before.
        stopReading();
        Saving started = new Saving(
                server,
                Map.copyOf(changes),
                Map.copyOf(originals),
                new ArrayList<>(List.of(onEnd))
        );
        saving = started;
        originals.putAll(changes);
        changes.clear();
        updateStatus("");
        Path file = file();
        Future<?> task = context.background().run(
                () -> {
                    io.save(file, checked);
                    return null;
                },
                done -> finishSaving(started),
                error -> undoSaving(started, error)
        );
        if (task.isCancelled()) {
            undoSaving(started, new UserException("error.closing"));
        }
    }

    private void finishSaving(Saving ended) {
        if (saving == ended) {
            saving = null;
            // The file can differ from the form, for example because values were trimmed.
            displayed = null;
            boolean active = server.process().state().isActive();
            updateStatus(texts.get(active ? "properties.saved.restart" : "properties.saved"));
            formNeeded = true;
            load();
        }
        ended.end(true);
    }

    /**
     * Marks the changes as unsaved again, together with those that the user has made meanwhile.
     */
    private void undoSaving(Saving ended, Throwable error) {
        boolean shown = saving == ended;
        if (shown) {
            saving = null;
            ended.sent().forEach((key, value) -> {
                String original = ended.originals().get(key);
                originals.put(key, original);
                setChange(key, changes.getOrDefault(key, value));
            });
            updateStatus("");
        }
        ended.end(false);
        // The user who exits without waiting has agreed to lose the changes, and a message would delay the exit.
        if (shown || !context.manager().closing()) {
            String name = ended.server().profile().name();
            context.dialogs().error(texts.get("properties.failed", name, texts.describe(error)));
        }
    }

    /**
     * Returns the values to save, or marks the wrong ones and returns nothing. Only changed settings are checked, so a
     * value that was already wrong in the file does not prevent saving the others.
     */
    private Optional<Map<String, String>> check() {
        Map<String, String> checked = new LinkedHashMap<>();
        VBox firstWrong = null;
        for (Map.Entry<String, VBox> cell : cells.entrySet()) {
            String key = cell.getKey();
            if (!changes.containsKey(key)) {
                continue;
            }
            clearError(key);
            try {
                checked.put(key, PropertyRules.check(key, changes.get(key)));
            } catch (UserException e) {
                showError(cell.getValue(), texts.describe(e));
                firstWrong = firstWrong == null ? cell.getValue() : firstWrong;
            }
        }
        if (firstWrong == null) {
            return Optional.of(checked);
        }
        status.setText(texts.get("properties.invalid"));
        // The filter could hide the wrong setting.
        filter.clear();
        scrollTo(firstWrong);
        firstWrong.getChildren().get(0).requestFocus();
        return Optional.empty();
    }

    private void showError(VBox cell, String text) {
        Label error = new Label(text);
        error.getStyleClass().add("field-error");
        error.setWrapText(true);
        cell.getChildren().get(0).getStyleClass().add("invalid");
        cell.getChildren().add(error);
    }

    private void clearError(String key) {
        VBox cell = cells.get(key);
        cell.getChildren().get(0).getStyleClass().remove("invalid");
        cell.getChildren().remove(1, cell.getChildren().size());
    }

    private void scrollTo(Node node) {
        scroll.applyCss();
        scroll.layout();
        Bounds target = rows.sceneToLocal(node.localToScene(node.getBoundsInLocal()));
        double visible = scroll.getViewportBounds().getHeight();
        double hidden = rows.getHeight() - visible;
        double top = scroll.getVvalue() * hidden;
        if (hidden > 0 && (target.getMinY() < top || target.getMaxY() > top + visible)) {
            scroll.setVvalue(Math.max(0, Math.min(1, (target.getCenterY() - visible / 2) / hidden)));
        }
    }

    private Path file() {
        return ServerLayout.properties(server.profile().directoryPath());
    }

    private VBox section(String key) {
        Label label = new Label(texts.get(key));
        label.getStyleClass().add("section");
        VBox section = new VBox(10, label);
        section.getStyleClass().add("card");
        section.managedProperty().bind(section.visibleProperty());
        rows.getChildren().add(section);
        return section;
    }

    private Node row(String key, String title, String value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("property-key");
        VBox labels = title == null ? new VBox(keyLabel) : new VBox(new Label(title), keyLabel);
        labels.setPrefWidth(330);
        labels.setMinWidth(330);
        labels.setAlignment(Pos.CENTER_LEFT);
        Control editor = editor(key, value);
        VBox cell = new VBox(4, editor);
        cell.setAlignment(Pos.CENTER_LEFT);
        cells.put(key, cell);
        HBox.setHgrow(cell, Priority.ALWAYS);
        HBox row = new HBox(12, labels, cell);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setUserData((key + " " + (title == null ? "" : title)).toLowerCase(Locale.ROOT));
        row.managedProperty().bind(row.visibleProperty());
        return row;
    }

    private Control editor(String key, String value) {
        if (value.equals("true") || value.equals("false")) {
            MFXToggleButton box = new MFXToggleButton();
            box.setSelected(Boolean.parseBoolean(value));
            return track(box, box.selectedProperty(), key, value);
        }
        if (CHOICES.getOrDefault(key, List.of()).contains(value)) {
            ComboBox<String> box = new ComboBox<>();
            box.getItems().setAll(CHOICES.get(key));
            box.setValue(value);
            box.setMaxWidth(Double.MAX_VALUE);
            return track(box, box.valueProperty(), key, value);
        }
        TextField field = key.endsWith("password") ? passwordField() : textField();
        field.setMaxWidth(Double.MAX_VALUE);
        field.setText(value);
        return track(field, field.textProperty(), key, value);
    }

    /**
     * Creating an {@link MFXTextField} takes over 10 ms, which is too slow for a form with dozens of fields.
     */
    private static TextField textField() {
        TextField field = new TextField();
        field.getStyleClass().add("mfx-text-field");
        return field;
    }

    /**
     * There are only a few passwords, and the standard field has no button to show them.
     */
    private static TextField passwordField() {
        MFXPasswordField field = new MFXPasswordField();
        field.setFloatMode(FloatMode.DISABLED);
        return field;
    }

    private Control track(Control control, Property<?> property, String key, String original) {
        originals.put(key, original);
        control.setAccessibleText(key);
        property.addListener((observable, old, value) -> {
            clearError(key);
            setChange(key, value == null ? null : value.toString());
            updateStatus("");
        });
        return control;
    }

    /**
     * @param value null if nothing is chosen
     */
    private void setChange(String key, String value) {
        if (value == null || value.equals(originals.get(key))) {
            changes.remove(key);
        } else {
            changes.put(key, value);
        }
    }

    /**
     * @param text shown if there is nothing to tell about the changes
     */
    private void updateStatus(String text) {
        if (isSaving()) {
            status.setText(texts.get("properties.saving"));
        } else {
            status.setText(changes.isEmpty() ? text : texts.get("unsaved"));
        }
        saveButton.setDisable(isSaving() || changes.isEmpty());
        reloadButton.setDisable(isSaving());
    }

    private void applyFilter() {
        String query = filter.getText().trim().toLowerCase(Locale.ROOT);
        for (Node section : rows.getChildren()) {
            boolean anyVisible = false;
            for (Node row : ((VBox) section).getChildren()) {
                if (row.getUserData() instanceof String searchable) {
                    row.setVisible(searchable.contains(query));
                    anyVisible |= row.isVisible();
                }
            }
            section.setVisible(anyVisible);
        }
    }
}
