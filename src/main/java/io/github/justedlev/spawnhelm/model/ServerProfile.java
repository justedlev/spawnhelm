package io.github.justedlev.spawnhelm.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.justedlev.spawnhelm.UserException;
import io.vavr.control.Try;
import lombok.With;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Everything needed to launch one server.
 *
 * @param jarName         the server's {@code .jar} file or the run script of Forge and NeoForge; see {@code ForgeFiles}
 * @param javaPath        path of the Java executable, or an empty string for the default one
 * @param javaArguments   additional arguments for Java, as typed by the user; see {@link Arguments}
 * @param serverArguments additional arguments for the server, in the same form
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ServerProfile(
        String id,
        String name,
        @With String directory,
        String jarName,
        @With int minRamMb,
        @With int maxRamMb,
        @With String javaPath,
        String javaArguments,
        String serverArguments,
        boolean serverWindow,
        boolean skipOutdatedWarning,
        boolean autoRestart
) {

    public static final int LOWEST_RAM_MB = 512;
    private static final int DEFAULT_MIN_RAM_MB = 1024;
    private static final int DEFAULT_MAX_RAM_MB = 2048;
    private static final int LOGGED_ID_LENGTH = 8;
    /**
     * The form of the ids that {@link #create} generates.
     */
    private static final Pattern GENERATED_ID = Pattern.compile(
            "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}"
    );
    /**
     * Java options that set the same memory limits as {@link #minRamMb} and {@link #maxRamMb}.
     */
    private static final List<String> MEMORY_OPTIONS =
            List.of("-Xms", "-Xmx", "-ms", "-mx", "-XX:InitialHeapSize=", "-XX:MaxHeapSize=");

    public ServerProfile {
        javaPath = javaPath == null ? "" : javaPath.trim();
        // Files from versions without custom arguments do not contain them.
        javaArguments = javaArguments == null ? "" : javaArguments.trim();
        serverArguments = serverArguments == null ? "" : serverArguments.trim();
    }

    /**
     * Describes a server that was not in the list before, with the default settings. It does not read the server's
     * files. To add a server, use {@code NewProfile}, which takes over the memory limits of Forge and NeoForge.
     */
    public static ServerProfile create(String name, Path jar) {
        Path absolute = jar.toAbsolutePath().normalize();
        return new ServerProfile(
                UUID.randomUUID().toString(),
                name,
                absolute.getParent().toString(),
                absolute.getFileName().toString(),
                DEFAULT_MIN_RAM_MB,
                DEFAULT_MAX_RAM_MB,
                "",
                "",
                "",
                false,
                false,
                false
        );
    }

    /**
     * Identifies the server in the log file, which can become public. The name and the folder can be private.
     */
    public String logName() {
        String text = String.valueOf(id);
        // The user can edit the file and choose an id with private data. Such a server gets a label made from it.
        String label = GENERATED_ID.matcher(text).matches() ? text
                : UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8)).toString();
        return "Server " + label.substring(0, LOGGED_ID_LENGTH);
    }

    public Path directoryPath() {
        return Path.of(directory);
    }

    public Path jarPath() {
        return directoryPath().resolve(jarName);
    }

    public void validate() throws UserException {
        if (name == null || name.isBlank()) {
            throw new UserException("error.name.empty");
        }
        validateMemory(minRamMb, maxRamMb);
        if (!javaPath.isEmpty() && !isFile(javaPath)) {
            throw new UserException("error.java.missing", javaPath);
        }
        for (String argument : Arguments.split(javaArguments)) {
            // Java would silently use the last value, so the memory shown in the settings would be wrong.
            if (MEMORY_OPTIONS.stream().anyMatch(argument::startsWith)) {
                throw new UserException("error.arguments.memory", argument);
            }
        }
        Arguments.split(serverArguments);
    }

    public static void validateMemory(int minRamMb, int maxRamMb) throws UserException {
        if (minRamMb < LOWEST_RAM_MB) {
            throw new UserException("error.ram.low", LOWEST_RAM_MB);
        }
        if (minRamMb > maxRamMb) {
            throw new UserException("error.ram.order");
        }
    }

    private static boolean isFile(String path) {
        return Try.of(() -> Path.of(path))
                .map(Files::isRegularFile)
                .recover(InvalidPathException.class, e -> false)
                .get();
    }
}
