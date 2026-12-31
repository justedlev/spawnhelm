package io.github.justedlev.spawnhelm.files;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.joran.spi.JoranException;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.status.Status;
import io.github.justedlev.spawnhelm.UserException;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Starts the log. {@code logback.xml} contains the patterns of the lines and the output to the standard error stream.
 * The file is added here, because Logback would replace variables in a path that comes from its configuration.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogSystem {

    /**
     * Logback also loads this file by itself, for messages before the first call.
     */
    private static final String CONFIGURATION = "/logback.xml";

    /**
     * Logs only to the standard error stream, also uncaught exceptions. Closes the files if they are open.
     */
    public static void startConsole() {
        logUncaughtExceptions();
        configure();
    }

    /**
     * Starts to write to files in the given directory and to log uncaught exceptions. Call {@link AppStorage#lock}
     * first, because another copy may be writing the same files.
     */
    public static void start(Path directory, LogSettings settings) {
        start(directory, settings, settings.fileSize());
    }

    static void start(Path directory, LogSettings settings, int maxFileSize) {
        logUncaughtExceptions();
        LoggerContext context = configure();
        // Messages of the libraries stay out of the file, because they can contain private data.
        Logger logger = context.getLogger(UserException.class.getPackageName());
        logger.setLevel(Level.valueOf(settings.level().name()));

        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern(context.getProperty("plain"));
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();

        LogArchives archives = new LogArchives(directory, maxFileSize, settings.historyDays(), settings.totalSize());
        RollingFileAppender<ILoggingEvent> file = new RollingFileAppender<>();
        file.setContext(context);
        file.setName("file");
        file.setFile(directory.resolve(settings.fileName()).toString());
        file.setEncoder(encoder);
        archives.setContext(context);
        archives.setParent(file);
        archives.start();
        file.setRollingPolicy(archives);
        file.start();
        if (file.isStarted()) {
            logger.addAppender(file);
            archives.tidyInBackground();
        } else {
            // The application works without the file, and the messages still go to the standard error stream.
            LOG.warn("The log file cannot be written", reason(context));
        }
    }

    private static void logUncaughtExceptions() {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> LOG.error("Uncaught exception", error));
    }

    /**
     * Whether the standard error stream is a terminal that shows colors. Java does not tell this for that stream, and
     * the others can be a terminal while it goes to a file. Linux names the target of the stream. Windows does not, so
     * there are no colors.
     */
    private static boolean supportsColors() {
        // See https://no-color.org
        String noColor = System.getenv("NO_COLOR");
        String terminal = System.getenv("TERM");
        if (noColor != null && !noColor.isEmpty() || terminal == null || terminal.equals("dumb")) {
            return false;
        }
        return Try.of(() -> Path.of("/proc/self/fd/2").toRealPath())
                .map(target -> target.toString().matches("/dev/(pts/\\d+|tty\\w*|console)"))
                .recover(IOException.class, e -> false)
                .get();
    }

    /**
     * Closes the files and starts again with only the standard error stream.
     */
    private static LoggerContext configure() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        context.getStatusManager().clear();
        context.putProperty("pid", String.valueOf(ProcessHandle.current().pid()));
        context.putProperty("console", supportsColors() ? "colored" : "plain");
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        try {
            configurator.doConfigure(LogSystem.class.getResource(CONFIGURATION));
        } catch (JoranException e) {
            throw new IllegalStateException(e);
        }
        return context;
    }

    /**
     * Logback only collects its own problems, such as the reason why a file cannot be opened. Its messages contain the
     * path, so only the error is used, or null if there is none.
     */
    private static Throwable reason(LoggerContext context) {
        return context.getStatusManager().getCopyOfStatusList().stream()
                .map(Status::getThrowable)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
