package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.files.ForgeFiles;
import javafx.stage.FileChooser;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Asks for the file that a server starts with.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ServerFileChooser {

    /**
     * Shows the dialog, and then reads the chosen file in the background.
     *
     * @param onChosen receives the file. Not called if the user has chosen none or one that cannot start a server.
     */
    static void choose(UiContext context, FileChooser chooser, Consumer<Path> onChosen) {
        List<String> patterns = new ArrayList<>(ForgeFiles.RUN_SCRIPTS);
        patterns.add(0, "*.jar");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(context.texts().get("filter.jar"), patterns));
        Optional.ofNullable(chooser.showOpenDialog(context.dialogs().owner()))
                .map(File::toPath)
                .ifPresent(chosen -> context.background().run(
                        () -> ForgeFiles.serverFile(chosen),
                        onChosen,
                        context.dialogs()::error
                ));
    }
}
