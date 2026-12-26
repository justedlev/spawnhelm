package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.Configuration;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.DefaultConfiguration;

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
        this(directory, Configuration.defaults());
    }

    private LogFile(Path directory, Configuration configuration) {
        this.directory = directory;
        name = configuration.logFileName();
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
            Configuration configuration = Configuration.load(file).configuration();
            LogFile log = new LogFile(directory, configuration);
            LogSystem.start(directory, configuration);
            return log;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    public String read() throws IOException {
        return Files.readString(directory.resolve(name));
    }

    /**
     * Windows cannot delete the temporary directory while the file is open.
     */
    @Override
    public void close() {
        Configurator.reconfigure(new DefaultConfiguration());
        Thread.setDefaultUncaughtExceptionHandler(previous);
    }
}
