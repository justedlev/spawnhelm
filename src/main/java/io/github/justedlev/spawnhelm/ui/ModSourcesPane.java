package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.files.KeyFile;
import io.github.justedlev.spawnhelm.model.ModSource;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Lets the user choose where mods come from. A saved key is never shown again.
 */
final class ModSourcesPane extends VBox {

    private static final String KEY_PAGE = "https://console.curseforge.com/";

    private final Map<ModSource, CheckBox> boxes = new EnumMap<>(ModSource.class);
    private final PasswordField key = new PasswordField();
    private final BooleanProperty invalid = new SimpleBooleanProperty();
    private final Label problem;
    private final Texts texts;
    private boolean keySaved;
    private boolean keyRemoved;

    /**
     * @param keySaved whether the user has entered a key before
     */
    ModSourcesPane(UiContext context, boolean keySaved) {
        super(12);
        this.keySaved = keySaved;
        texts = context.texts();
        // It keeps its place while it is empty, because the dialog does not grow after it was opened.
        problem = InstallPlanPane.wrapped("", "caption");
        problem.setId("modSourceProblem");
        problem.getStyleClass().add("starting");
        getChildren().add(InstallPlanPane.wrapped(texts.get("sources.hint"), "muted"));
        Stream.of(ModSource.values()).forEach(source -> getChildren().add(choice(context, source)));
        getChildren().addAll(keyRow(context), problem);
        update();
    }

    private VBox choice(UiContext context, ModSource source) {
        CheckBox box = new CheckBox(source.title());
        box.setId("modSource" + source);
        box.setSelected(context.modSources().enabled().contains(source));
        box.setOnAction(event -> update());
        boxes.put(source, box);
        return new VBox(2, box, InstallPlanPane.wrapped(texts.get("sources.sent." + source), "caption"));
    }

    private VBox keyRow(UiContext context) {
        key.setId("modSourceKey");
        key.getStyleClass().add("mfx-text-field");
        key.setAccessibleText(texts.get("sources.key"));
        key.textProperty().addListener((property, old, text) -> update());
        HBox.setHgrow(key, Priority.ALWAYS);
        Hyperlink get = new Hyperlink(texts.get("sources.key.get"));
        get.setMinWidth(USE_PREF_SIZE);
        get.setOnAction(event -> context.openDocument().accept(KEY_PAGE));
        Hyperlink remove = new Hyperlink(texts.get("sources.key.remove"));
        remove.setId("removeModSourceKey");
        remove.setMinWidth(USE_PREF_SIZE);
        remove.managedProperty().bind(remove.visibleProperty());
        remove.setVisible(keySaved);
        remove.setOnAction(event -> {
            keySaved = false;
            keyRemoved = true;
            remove.setVisible(false);
            key.clear();
            update();
        });
        HBox row = new HBox(8, key, get, remove);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(
                4,
                new Label(texts.get("sources.key")),
                row,
                InstallPlanPane.wrapped(texts.get("sources.key.hint"), "caption")
        );
    }

    private void update() {
        String text = key.getText().trim();
        key.setPromptText(texts.get(keySaved ? "sources.key.saved" : "sources.key.prompt"));
        boolean malformed = !text.isEmpty() && !KeyFile.isValid(text);
        boolean missing = text.isEmpty() && !keySaved && boxes.get(ModSource.CURSEFORGE).isSelected();
        if (malformed) {
            problem.setText(texts.get("sources.key.invalid"));
        } else {
            problem.setText(missing ? texts.get("sources.key.missing") : "");
        }
        invalid.set(malformed || missing);
    }

    /**
     * Whether the choice cannot be saved.
     */
    BooleanProperty invalidProperty() {
        return invalid;
    }

    List<ModSource> chosen() {
        return boxes.entrySet().stream()
                .filter(box -> box.getValue().isSelected())
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * Saves a new key or deletes the old one, as the user wants. Call it after the dialog was closed.
     */
    void saveKey(KeyFile file) throws IOException {
        String text = key.getText().trim();
        if (!text.isEmpty()) {
            file.save(text);
        } else if (keyRemoved) {
            file.delete();
        }
    }
}
