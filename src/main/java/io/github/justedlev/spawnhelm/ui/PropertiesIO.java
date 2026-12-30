package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.files.PropertiesFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Everything that {@link PropertiesController} does with {@code server.properties}. Each step can block for any time if
 * the drive does not answer, so none of them may run on the interface thread. Tests replace them to block or to fail at
 * a known point.
 */
class PropertiesIO {

    /**
     * @param exists whether there is a file, because the server only creates it during its first start
     */
    record Content(Map<String, String> values, boolean exists) {
    }

    Content read(Path file) throws IOException {
        return new Content(PropertiesFile.read(file), Files.exists(file));
    }

    void save(Path file, Map<String, String> changes) throws IOException {
        PropertiesFile.update(file, changes);
    }
}
