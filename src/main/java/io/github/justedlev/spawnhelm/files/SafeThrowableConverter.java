package io.github.justedlev.spawnhelm.files;

import ch.qos.logback.classic.pattern.ThrowableHandlingConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import io.github.justedlev.spawnhelm.UserException;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.FileSystemException;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Writes the error of a log entry, as {@code %safeEx} in {@code logback.xml}. Unlike {@code %ex} of Logback, it leaves
 * out the messages of errors, because users attach the log to public reports, and a message can contain private data,
 * such as a path or a line of a file. Only messages that are known to be harmless stay.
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
     * Frequent messages of the operating system.
     */
    private static final Set<String> SYSTEM = Set.of(
            "No space left on device",
            "There is not enough space on the disk", "Input/output error", "Read-only file system",
            "Too many open files", "Connection reset", "Broken pipe"
    );

    @Override
    public String convert(ILoggingEvent event) {
        // Logback has another type only for errors that come from another process.
        if (!(event.getThrowableProxy() instanceof ThrowableProxy proxy)) {
            return "";
        }
        Throwable error = proxy.getThrowable();
        if (error instanceof UserException user) {
            return ": " + user.key() + Stream.of(user.getStackTrace())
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
     * Names an error in one line: its type, and its message only if that cannot contain private data.
     */
    public static String describe(Throwable error) {
        if (error instanceof UserException user) {
            return user.key();
        }
        String type = error.getClass().getName();
        String message = error.getMessage();
        if (message == null) {
            return type;
        }
        return type + harmless(error, message)
                .map(text -> ": " + text.replaceAll("\\p{Cntrl}+", " "))
                .orElse(" (message left out)");
    }

    private static Optional<String> harmless(Throwable error, String message) {
        return switch (error) {
            // The rest of the message is the path.
            case FileSystemException file -> Optional.ofNullable(file.getReason());
            // These describe the code and not the data.
            case NullPointerException e -> Optional.of(message);
            case IndexOutOfBoundsException e -> Optional.of(message);
            case ClassCastException e -> Optional.of(message);
            case MissingResourceException e -> Optional.of(message);
            case NoClassDefFoundError e -> Optional.of(message);
            case OutOfMemoryError e -> Optional.of(message);
            default -> Optional.of(CODE.matcher(message))
                    .filter(Matcher::lookingAt)
                    .map(Matcher::group)
                    .or(() -> Optional.of(message).filter(SYSTEM::contains));
        };
    }

    /**
     * Has the same stack trace as an error, but another description. Java prints the trace in its usual form.
     */
    private static final class Trace extends Throwable {

        private final String description;

        private Trace(String description) {
            this.description = description;
        }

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
