package io.github.justedlev.spawnkeeper.files;

import ch.qos.logback.classic.LoggerContext;
import io.github.justedlev.spawnkeeper.Configuration;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Writes the log to a folder of a test.
 */
public final class LogFile implements AutoCloseable {

    private final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
    private final Path directory;
    private final String name;

    /**
     * Only for a log that the test starts itself.
     */
    public LogFile(Path directory) {
        this(directory, Configuration.defaults().logging());
    }

    private LogFile(Path directory, LogSettings settings) {
        this.directory = directory;
        name = settings.fileName();
    }

    public static LogFile start(Path directory) {
        return start(directory, "");
    }

    /**
     * @param settings lines of {@code spawnkeeper.properties}
     */
    public static LogFile start(Path directory, String settings) {
        try {
            Path file = Files.createDirectories(directory).resolve("test.properties");
            Files.writeString(file, settings);
            LogSettings logging = Configuration.load(file).configuration().logging();
            LogFile log = new LogFile(directory, logging);
            LogSystem.start(directory, logging);
            return log;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    public String read() throws IOException {
        return Files.readString(directory.resolve(name));
    }

    /**
     * Also waits for the compression. Windows cannot delete the temporary directory while a file is open.
     */
    @Override
    public void close() {
        ((LoggerContext) LoggerFactory.getILoggerFactory()).reset();
        Thread.setDefaultUncaughtExceptionHandler(previous);
    }
}
