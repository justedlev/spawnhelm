package io.github.justedlev.spawnkeeper.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The names that the user can give to the current log file.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogFileName {

    /**
     * Most file systems allow 255 bytes. The rest is for copies, whose names are longer.
     */
    private static final int MAX_BYTES = 200;
    private static final Pattern FORBIDDEN = Pattern.compile("[<>:\"/\\\\|?*\\p{Cntrl}]");
    /**
     * Windows opens a device instead of a file with such a name, whatever the extension is.
     */
    private static final Pattern DEVICE = Pattern.compile(
            "(con|prn|aux|nul|conin\\$|conout\\$|(com|lpt)[0-9\u00B9\u00B2\u00B3]) *(\\..*)?", Pattern.CASE_INSENSITIVE
    );
    /**
     * The archives, also extracted or unfinished ones, and the log files of version 1.2.0 and earlier. With such a name,
     * the current file could be deleted as an old one.
     */
    private static final Pattern OLDER = Pattern.compile(
            "spawnkeeper-\\d{4}-\\d\\d-\\d\\d-\\d+\\.log(\\..*)?|spawnkeeper\\.\\d+\\.log",
            Pattern.CASE_INSENSITIVE
    );

    /**
     * Returns the name if it is a plain file name on Windows and Linux that Spawnkeeper does not use for anything else.
     *
     * @throws IllegalArgumentException if this system cannot use the name
     */
    public static Optional<String> parse(String text) {
        return Optional.of(text)
                .filter(name -> !name.isBlank() && name.equals(name.strip()))
                // Windows removes a dot at the end. This also refuses "." and "..".
                .filter(name -> !name.endsWith("."))
                .filter(name -> !FORBIDDEN.matcher(name).find() && !DEVICE.matcher(name).matches())
                .filter(name -> name.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES)
                // Log4j would replace a variable.
                .filter(name -> !name.contains("${"))
                .filter(name -> !OLDER.matcher(name).matches() && !AppStorage.isDataFile(name))
                // Some characters do not exist in the character set of the system.
                .map(name -> Path.of(name).toString());
    }
}
