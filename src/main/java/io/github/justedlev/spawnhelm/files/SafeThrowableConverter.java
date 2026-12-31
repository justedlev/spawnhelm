package io.github.justedlev.spawnhelm.files;

import ch.qos.logback.classic.pattern.ThrowableHandlingConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import io.github.justedlev.spawnhelm.UserException;
import lombok.RequiredArgsConstructor;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.FileSystemException;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Writes the error of a log entry, as {@code %safeEx} in {@code logback.xml}. Unlike {@code %ex} of Logback, it leaves
 * out the messages of errors, because users attach the log to public reports, and a message can contain private data,
 * such as a path or a line of a file. Only codes and texts that are listed here stay. The type of an error is not
 * enough to keep its message, because it does not tell who wrote the message.
 *
 * <p>A problem that the user can solve needs no stack trace. Its text key and the place that found it are added to the
 * message.
 */
public final class SafeThrowableConverter extends ThrowableHandlingConverter {

    /**
     * The status of a service, or the number that the system gives when a program cannot be started.
     */
    private static final Pattern CODE = Pattern.compile(
            "(?:HTTP \\d{3}|(?:CreateProcess |Exec failed, )?error(?:=|: )\\d{1,5})\\b"
    );
    /**
     * Frequent messages of the operating system and of Java, which are always the same.
     */
    private static final Set<String> FIXED = Set.of(
            "No space left on device",
            "There is not enough space on the disk",
            "Input/output error",
            "Read-only file system",
            "Too many open files",
            "Permission denied",
            "Operation not permitted",
            "Device or resource busy",
            "Is a directory",
            "Not a directory",
            "File name too long",
            "The process cannot access the file because it is being used by another process",
            "Connection reset",
            "Broken pipe",
            "Java heap space",
            "GC overhead limit exceeded",
            "Metaspace"
    );
    private static final ResourceBundle TEXTS = ResourceBundle.getBundle("i18n.messages", Locale.ROOT);

    @Override
    public String convert(ILoggingEvent event) {
        // Logback has another type only for errors that come from another process.
        if (!(event.getThrowableProxy() instanceof ThrowableProxy proxy)) {
            return "";
        }
        Throwable error = proxy.getThrowable();
        if (error instanceof UserException user) {
            return ": " + describe(user) + Stream.of(user.getStackTrace())
                    .findFirst()
                    .map(place -> " (" + place.getFileName() + ":" + place.getLineNumber() + ")")
                    .orElse("");
        }
        StringWriter text = new StringWriter();
        copy(error, new IdentityHashMap<>()).printStackTrace(new PrintWriter(text));
        return System.lineSeparator() + text.toString().stripTrailing();
    }

    private static Trace copy(Throwable error, Map<Throwable, Trace> known) {
        Trace existing = known.get(error);
        if (existing != null) {
            return existing;
        }
        Trace copy = new Trace(describe(error));
        known.put(error, copy);
        copy.setStackTrace(error.getStackTrace());
        if (error.getCause() != null) {
            copy.initCause(copy(error.getCause(), known));
        }
        for (Throwable suppressed : error.getSuppressed()) {
            copy.addSuppressed(copy(suppressed, known));
        }
        return copy;
    }

    /**
     * Names an error in one line: its type, and the part of its message that cannot contain private data. A problem that
     * the user can solve has a text key instead.
     */
    public static String describe(Throwable error) {
        if (error instanceof UserException user) {
            return Optional.ofNullable(user.key())
                    .filter(TEXTS::containsKey)
                    .orElse(UserException.class.getName());
        }
        String type = error.getClass().getName();
        if (error.getMessage() == null) {
            return type;
        }
        // The message of a file error begins with the path, which can look like a code.
        String message = error instanceof FileSystemException file ? file.getReason() : error.getMessage();
        return type + Optional.ofNullable(message)
                .flatMap(SafeThrowableConverter::harmless)
                .map(text -> ": " + text)
                .orElse(" (message left out)");
    }

    private static Optional<String> harmless(String message) {
        return Optional.of(CODE.matcher(message))
                .filter(Matcher::lookingAt)
                .map(Matcher::group)
                .or(() -> Optional.of(message).filter(FIXED::contains));
    }

    /**
     * Has the same stack trace as an error, but another description. Java prints the trace in its usual form.
     */
    @RequiredArgsConstructor
    private static final class Trace extends Throwable {

        private final String description;

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }

        @Override
        public String toString() {
            return description;
        }
    }
}
