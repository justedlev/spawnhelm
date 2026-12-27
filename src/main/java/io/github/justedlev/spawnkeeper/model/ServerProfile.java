package io.github.justedlev.spawnkeeper.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.justedlev.spawnkeeper.UserException;
import io.vavr.control.Try;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything needed to launch one server.
 *
 * @param jarName         the server's {@code .jar} file, or the run script of Forge and NeoForge, which
 *                        {@code ForgeFiles} reads
 * @param javaPath        path of the Java executable, or an empty string for the default one
 * @param javaArguments   additional arguments for Java, as typed by the user; see {@link Arguments}
 * @param serverArguments additional arguments for the server, in the same form
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ServerProfile(
        String id,
        String name,
        String directory,
        String jarName,
        int minRamMb,
        int maxRamMb,
        String javaPath,
        String javaArguments,
        String serverArguments,
        boolean serverWindow,
        boolean skipOutdatedWarning,
        boolean autoRestart
) {

    public static final int LOWEST_RAM_MB = 512;
    /**
     * The first part of the ids that Spawnkeeper creates.
     */
    private static final Pattern LOGGED_ID = Pattern.compile("([0-9a-f]{8})(?:-[0-9a-f-]*)?");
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

    public ServerProfile withPaths(String newDirectory, String newJavaPath) {
        return new ServerProfile(
                id, name, newDirectory, jarName, minRamMb, maxRamMb, newJavaPath,
                javaArguments, serverArguments, serverWindow, skipOutdatedWarning, autoRestart
        );
    }

    /**
     * Identifies the server in the log file, which can become public. The name and the folder can be private, and also
     * an id that the user has written into the list of servers.
     */
    public String logName() {
        return Optional.ofNullable(id)
                .map(LOGGED_ID::matcher)
                .filter(Matcher::matches)
                .map(matcher -> "Server " + matcher.group(1))
                .orElse("Server (unusual id)");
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
