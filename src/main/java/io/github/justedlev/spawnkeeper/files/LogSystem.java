package io.github.justedlev.spawnkeeper.files;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;
import ch.qos.logback.core.spi.ScanException;
import ch.qos.logback.core.util.OptionHelper;
import ch.qos.logback.core.util.StatusPrinter2;
import io.github.justedlev.spawnkeeper.Configuration;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Starts the log, as Spring Boot does: the settings become system properties, which {@code logback-spawnkeeper.xml}
 * reads.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogSystem {

    /**
     * Not {@code logback.xml}, because Logback loads that before the settings are known.
     */
    private static final String CONFIGURATION = "/logback-spawnkeeper.xml";
    private static final String CONSOLE_CONFIGURATION = "/logback.xml";
    private static final String PREFIX = "spawnkeeper.logging.";

    /**
     * Logs only to the standard error stream, also uncaught exceptions. Closes the files if they are open.
     */
    public static void startConsole() {
        logUncaughtExceptions();
        configure(CONSOLE_CONFIGURATION);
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
        // Logback would replace a variable in the path.
        set("dollar", "$");
        String path = directory.toString().replace("$", "${" + PREFIX + "dollar}");
        if (!isReadable(path)) {
            startConsole();
            LOG.warn("The log file cannot be written, because the path of its folder contains a single brace");
            return;
        }
        set("level", configuration.logLevel());
        set("directory", path);
        set("file-name", configuration.logFileName());
        set("file-size", maxFileSize);
        // A percent sign has a special meaning in the names of the archives, and Logback cannot escape it in a path.
        // This is a date that consists only of the sign.
        set("archive-directory", path.replace("%", "%d{\"'%'\", aux}"));
        set("history-days", configuration.logHistory());
        set("total-size", configuration.logTotalSize());
        IOException problem = null;
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            problem = e;
        }
        configure(CONFIGURATION);
        if (problem != null) {
            // The application works without the file, and the messages still go to the standard error stream.
            LOG.warn("The log file cannot be written", problem);
        }
    }

    /**
     * Logback uses braces for variables and cannot read a path with only one of a pair. It would write the log to a
     * folder with the name of the variable instead.
     */
    private static boolean isReadable(String path) {
        try {
            OptionHelper.substVars(path, (LoggerContext) LoggerFactory.getILoggerFactory());
            return true;
        } catch (ScanException | IllegalArgumentException e) {
            return false;
        }
    }

    private static void logUncaughtExceptions() {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> LOG.error("Uncaught exception", error));
    }

    /**
     * Whether the standard error stream is a terminal that shows colors. Java only tells whether the input and the
     * output are one, and says nothing about this stream, which can still go to a file. Linux names its target.
     *
     * <p>Windows has no such name, so there are no colors.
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

    private static void set(String name, Object value) {
        System.setProperty(PREFIX + name, value.toString());
    }

    /**
     * Closes the open files, also after waiting for a compression, and starts again with another configuration.
     */
    private static void configure(String resource) {
        set("pid", ProcessHandle.current().pid());
        set("console", supportsColors() ? "colored" : "plain");
        long start = System.currentTimeMillis();
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        try {
            configurator.doConfigure(LogSystem.class.getResource(resource));
        } catch (JoranException e) {
            throw new IllegalStateException(e);
        }
        // Logback only collects its own problems, such as a file that cannot be opened.
        StatusPrinter2 printer = new StatusPrinter2();
        printer.setPrintStream(System.err);
        printer.printInCaseOfErrorsOrWarnings(context, start);
    }
}
