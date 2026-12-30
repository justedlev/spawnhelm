package io.github.justedlev.spawnhelm.architecture.sample.ui;

import io.github.justedlev.spawnhelm.architecture.sample.files.StorageWithoutServer;
import javafx.scene.paint.Color;

public record Window(StorageWithoutServer storage, Color color) {
}
