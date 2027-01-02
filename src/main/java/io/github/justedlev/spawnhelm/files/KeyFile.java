package io.github.justedlev.spawnhelm.files;

import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A key of the user for a service, in a file of its own. It is not encrypted, but on Linux only the user can read it.
 * On Windows, the folder of the user has the same protection. Never log a key or show it again.
 */
@RequiredArgsConstructor
public final class KeyFile {

    /**
     * Visible ASCII characters, because the key is sent in a header.
     */
    private static final Pattern KEY = Pattern.compile("[\\x21-\\x7E]{1,500}");

    private final Path file;

    public static boolean isValid(String key) {
        return KEY.matcher(key).matches();
    }

    /**
     * Returns nothing if there is no key, or if the file contains something else.
     */
    public Optional<String> load() throws IOException {
        if (!AppStorage.exists(file)) {
            return Optional.empty();
        }
        // Every byte is a character in this encoding, so a damaged file is not an error.
        return Optional.of(Files.readString(file, StandardCharsets.ISO_8859_1))
                .map(String::trim)
                .filter(KeyFile::isValid);
    }

    public void save(String key) throws IOException {
        if (!isValid(key)) {
            throw new IllegalArgumentException("Invalid key");
        }
        SafeFiles.writePrivate(file, key.getBytes(StandardCharsets.ISO_8859_1));
    }

    public void delete() throws IOException {
        Files.deleteIfExists(file);
    }
}
