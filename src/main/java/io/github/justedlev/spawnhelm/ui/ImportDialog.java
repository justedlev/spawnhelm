package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.ServerArchive;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerTransfer;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.github.palexdev.materialfx.controls.MFXTextField;
import io.github.palexdev.materialfx.enums.FloatMode;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.DirectoryChooser;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shows what is in an exported server, and imports it if the user agrees. The result is the server in the list.
 */
final class ImportDialog extends TransferDialog<Server> {

    private static final double VALUE_WIDTH = 340;
    private static final double ARGUMENTS_HEIGHT = 110;
    /**
     * Invisible characters, some of which change the order of the others. They could hide a dangerous argument.
     */
    private static final Pattern INVISIBLE = Pattern.compile("\\p{Cf}");

    private final ServerArchive archive;
    private final int ramLimitMb = SettingsController.recommendedRamMb();
    private final MFXTextField name = new MFXTextField();
    private final MFXTextField location = new MFXTextField();

    ImportDialog(UiContext context, ServerArchive archive) {
        super(context, context.texts().get("import-file.title"), context.texts().get("import-file.button"));
        this.archive = archive;
        name.setText(archive.settings().name());
        name.setId("importName");
        location.setText(context.serversDirectory().toString());
        location.setId("importLocation");
        for (MFXTextField field : List.of(name, location)) {
            field.setFloatMode(FloatMode.DISABLED);
            field.setMaxWidth(Double.MAX_VALUE);
        }
        setDetails(
                InstallPlanPane.wrapped(texts.get("import-file.trust"), "notice"),
                content(),
                InstallPlanPane.wrapped(texts.get("import-file.hint"), "muted")
        );
    }

    private Node content() {
        MFXButton browse = new MFXButton(texts.get("action.browse"));
        browse.setMinWidth(MFXButton.USE_PREF_SIZE);
        browse.setOnAction(event -> chooseLocation());
        HBox.setHgrow(location, Priority.ALWAYS);
        GridPane.setHgrow(name, Priority.ALWAYS);
        ServerArchive.Settings settings = archive.settings();
        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.addRow(0, label("create.name"), name);
        grid.addRow(1, label("create.location"), new HBox(8, location, browse));
        grid.addRow(2, label("settings.jar"), value("importJar", settings.jarName()));
        grid.addRow(3, label("settings.ram"), value("importMemory", memory(settings)));
        grid.addRow(4, label("settings.arguments.java"), arguments("importJavaArguments", settings.javaArguments()));
        grid.addRow(
                5,
                label("settings.arguments.server"),
                arguments("importServerArguments", settings.serverArguments())
        );
        return grid;
    }

    private Label label(String key) {
        Label label = new Label(texts.get(key));
        label.setMinWidth(Label.USE_PREF_SIZE);
        return label;
    }

    private static Label value(String id, String text) {
        Label label = new Label(INVISIBLE.matcher(text)
                .replaceAll(match -> "\\\\u{%X}".formatted(match.group().codePointAt(0))));
        label.setId(id);
        label.setWrapText(true);
        label.setPrefWidth(VALUE_WIDTH);
        label.setMinHeight(Label.USE_PREF_SIZE);
        return label;
    }

    /**
     * Shows several lines at once. Longer arguments can be scrolled, so that none of them is cut off.
     */
    private Node arguments(String id, String text) {
        Label label = value(id, text == null || text.isBlank() ? texts.get("import-file.no-arguments") : text);
        ScrollPane scroll = new ScrollPane(label) {
            @Override
            protected double computeMinHeight(double width) {
                // Otherwise, only the first lines are visible, and the user could miss that there are more.
                return Math.min(ARGUMENTS_HEIGHT, Math.ceil(label.prefHeight(VALUE_WIDTH)) + 2);
            }

            @Override
            protected double computePrefHeight(double width) {
                return computeMinHeight(width);
            }
        };
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("plain-scroll");
        return scroll;
    }

    private String memory(ServerArchive.Settings settings) {
        MemorySize size = new MemorySize(texts);
        ServerArchive.Settings fitting = settings.withMemoryUpTo(ramLimitMb);
        String memory = size.format(fitting.minRamMb()) + " \u2013 " + size.format(fitting.maxRamMb());
        return fitting.maxRamMb() < settings.maxRamMb()
                ? texts.get("import-file.memory-lowered", memory, size.format(settings.maxRamMb())) : memory;
    }

    private void chooseLocation() {
        DirectoryChooser chooser = new DirectoryChooser();
        File directory = chooser.showDialog(getDialogPane().getScene().getWindow());
        if (directory != null) {
            location.setText(directory.getPath());
        }
    }

    @Override
    void begin() {
        String serverName = name.getText().trim();
        Path directory;
        try {
            directory = ServerFolder.choose(serverName, location.getText());
        } catch (UserException e) {
            showStatus(texts.describe(e));
            return;
        }
        run(
                texts.get("import-file.running"),
                progress -> ServerTransfer.importFrom(
                        archive,
                        context.manager(),
                        serverName,
                        directory,
                        ramLimitMb,
                        progress
                )
        );
    }
}
