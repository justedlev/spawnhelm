package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.Configuration;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.logging.log4j.core.config.Configurator;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Starts the log, as Spring Boot does: the settings become system properties, which {@code log4j2-spawnkeeper.xml}
 * reads.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogSystem {

    /**
     * Not {@code log4j2.xml}, because Log4j would load that before the settings are known.
     */
    private static final String CONFIGURATION = "/log4j2-spawnkeeper.xml";
    private static final String CONSOLE_CONFIGURATION = "/log4j2-spawnkeeper-console.xml";
    private static final String PREFIX = "spawnkeeper.logging.";
    /**
     * The highest number that {@code logging.files} allows.
     */
    private static final int MAX_FILES = 20;

    /**
     * Logs only to the standard error stream, also uncaught exceptions. Closes the files if they are open.
     */
    public static void startConsole() {
        logUncaughtExceptions();
        Configurator.reconfigure(resource(CONSOLE_CONFIGURATION));
    }

    /**
     * Starts to write to files in the given directory and to log uncaught exceptions. The directory must be reserved
     * with {@link AppStorage#lock}, because two processes would damage each other's files.
     */
    public static void start(Path directory, Configuration configuration) {
        start(directory, configuration, configuration.logFileSize());
    }

    static void start(Path directory, Configuration configuration, int maxFileSize) {
        logUncaughtExceptions();
        set("level", configuration.logLevel());
        String name = configuration.logFileName();
        set("directory", directory);
        set("file-name", name);
        // A percent sign has a special meaning in the names of older files.
        set("older-files", directory.resolve(name).toString().replace("%", "%%"));
        set("file-size", maxFileSize);
        // Log4j always keeps one older file, so a single file needs the list below.
        set("highest-index", Math.max(1, configuration.logFiles() - 1));
        set(
                "unwanted-files",
                IntStream.rangeClosed(configuration.logFiles(), MAX_FILES)
                        .mapToObj(String::valueOf)
                        // The name can contain characters with a special meaning in a regular expression.
                        .collect(Collectors.joining("|", Pattern.quote(name + ".") + "(", ")"))
        );
        IOException problem = null;
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            problem = e;
        }
        Configurator.reconfigure(resource(CONFIGURATION));
        if (problem != null) {
            // The application works without the file, and the messages still go to the standard error stream.
            LOG.warn("The log file cannot be written", problem);
        }
    }

    private static void logUncaughtExceptions() {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> LOG.error("Uncaught exception", error));
    }

    private static void set(String name, Object value) {
        System.setProperty(PREFIX + name, value.toString());
    }

    private static URI resource(String name) {
        try {
            return LogSystem.class.getResource(name).toURI();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
