package io.github.justedlev.spawnhelm.ui;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Finds the folder in which a file dialog opens. JavaFX refuses to open a dialog in a folder that does not exist.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class InitialFolder {

    /**
     * Looks for the folder in the background, because its drive may not answer.
     *
     * @param open opens the dialog. Receives null if the folder does not exist, which means the default one.
     */
    static void find(UiContext context, Path folder, Consumer<File> open) {
        context.background().run(() -> existing(folder), open, context.dialogs()::error);
    }

    /**
     * Returns the folder, or null if it does not exist. Only for the background.
     */
    static File existing(Path folder) {
        return Files.isDirectory(folder) ? folder.toFile() : null;
    }
}
