package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.files.ServerArchive;
import io.github.justedlev.spawnkeeper.server.Server;
import io.github.justedlev.spawnkeeper.server.ServerTransfer;
import io.github.palexdev.materialfx.controls.MFXToggleButton;
import javafx.scene.control.Label;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Exports a server to a file. The result is that file.
 */
final class ExportDialog extends TransferDialog<Path> {

    private final Server server;
    private final MFXToggleButton backups = new MFXToggleButton();
    private final MFXToggleButton logs = new MFXToggleButton();
    private final Label size = InstallPlanPane.wrapped("", "section");
    /**
     * Compared by identity: a new choice replaces the object, which stops the previous measurement. Null after closing.
     */
    private volatile ServerArchive.Parts measured;

    ExportDialog(UiContext context, Server server) {
        super(
                context, context.texts().get("export.title", server.profile().name()),
                context.texts().get("export.button")
        );
        this.server = server;
        backups.setId("exportBackups");
        backups.setText(texts.get("export.backups"));
        logs.setId("exportLogs");
        logs.setText(texts.get("export.logs"));
        size.setId("exportSize");
        for (MFXToggleButton toggle : List.of(backups, logs)) {
            toggle.selectedProperty().addListener((property, old, selected) -> measure());
        }
        setDetails(
                InstallPlanPane.wrapped(texts.get("export.text", server.profile().directory()), "label"),
                backups, logs, size, InstallPlanPane.wrapped(texts.get("export.private"), "notice")
        );
        setOnHidden(event -> measured = null);
        measure();
    }

    private ServerArchive.Parts parts() {
        return new ServerArchive.Parts(backups.isSelected(), logs.isSelected());
    }

    private void measure() {
        ServerArchive.Parts parts = parts();
        measured = parts;
        size.setText(texts.get("export.measuring"));
        Path folder = server.profile().directoryPath();
        context.background().run(
                () -> ServerArchive.measure(
                        folder, parts, share -> {
                            if (measured != parts) {
                                throw new InterruptedIOException("Another choice is measured");
                            }
                        }
                ), bytes -> show(parts, texts.get("export.size", new UsageTexts(texts).size(OptionalLong.of(bytes)))),
                error -> {
                    if (measured == parts) {
                        show(parts, describe(error));
                    }
                }
        );
    }

    @Override
    String describe(Throwable error) {
        return texts.describe(server.profile(), error);
    }

    private void show(ServerArchive.Parts parts, String text) {
        if (measured == parts) {
            size.setText(text);
            resize();
        }
    }

    @Override
    void begin() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(texts.get("export.choose"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(texts.get("filter.server"), "*.zip"));
        String name = ServerFolder.fileName(server.profile().name());
        chooser.setInitialFileName((name.isEmpty() ? "server" : name) + ".zip");
        chooser.setInitialDirectory(Optional.of(context.serversDirectory())
                .filter(Files::isDirectory)
                .map(Path::toFile)
                .orElse(null));
        File file = chooser.showSaveDialog(getDialogPane().getScene().getWindow());
        if (file != null) {
            exportTo(file.toPath());
        }
    }

    void exportTo(Path file) {
        ServerArchive.Parts parts = parts();
        run(
                Background.Load.FILES, texts.get("export.running"),
                progress -> ServerTransfer.exportTo(server, parts, file, progress)
        );
    }
}
