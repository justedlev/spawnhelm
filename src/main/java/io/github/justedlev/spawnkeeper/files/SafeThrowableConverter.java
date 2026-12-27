package io.github.justedlev.spawnkeeper.files;

import ch.qos.logback.classic.pattern.ThrowableHandlingConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import io.github.justedlev.spawnkeeper.UserException;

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
 * Writes the error of a log entry, as {@code %safeEx} in {@code logback-spawnkeeper-base.xml}. Unlike {@code %ex} of
 * Logback, it leaves out the messages of errors, because users attach the log to public reports, and a message can
 * contain private data, such as a path or a line of a file. Only messages that are known to be harmless stay. The
 * development guide explains how to add one.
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
     * Java writes these messages itself. They name code, and never values other than numbers.
     */
    private static final Pattern NULL_POINTER = Pattern.compile(
            "Cannot (?:(?:invoke|read field|assign field) \"[^\"]+\"|(?:load from|store to) [a-z/]+ array"
                    + "|read the array length|throw exception|enter synchronized block)"
                    + "(?: because (?:the return value of )?\"[^\"]+\" is null)?\\z"
    );
    private static final Pattern INDEX = Pattern.compile(
            "(?:(?:String )?[Ii]ndex(?: out of range)?:? -?\\d+"
                    + "(?: out of bounds for length \\d+|, (?:[Ss]ize|length):? \\d+)?"
                    + "|Range \\[-?\\d+, -?\\d+(?: \\+ -?\\d+)?\\) out of bounds for length \\d+"
                    + "|begin -?\\d+, end -?\\d+, length \\d+"
                    + "|arraycopy: [a-z ]+ -?\\d+ out of bounds for [a-z ]+\\[\\d+])\\z"
    );
    private static final Pattern CLASS_CAST = Pattern.compile(
            "class [\\w.$\\[;/]+ cannot be cast to class [\\w.$\\[;/]+|Cannot cast [\\w.$\\[;/]+ to [\\w.$\\[;/]+\\z"
    );
    private static final Pattern MISSING_CLASS = Pattern.compile(
            "(?:Could not initialize class )?[a-zA-Z]\\w*(?:[./][\\w$]+)+(?: \\(wrong name: [\\w$/]+\\))?\\z"
    );
    private static final Pattern MISSING_TEXT = Pattern.compile(
            "Can't find resource for bundle java\\.util\\.PropertyResourceBundle, key [a-z][a-z0-9.-]*\\z"
    );
    private static final Pattern MEMORY = Pattern.compile(
            "Java heap space|GC overhead limit exceeded|Metaspace|Compressed class space"
                    + "|Requested array size exceeds VM limit|Required length exceeds implementation limit"
                    + "|unable to create native thread|Cannot reserve \\d+ bytes of direct buffer memory"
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
        // Logback only has another type for errors that come from another process.
        if (!(event.getThrowableProxy() instanceof ThrowableProxy proxy)) {
            return "";
        }
        Throwable error = proxy.getThrowable();
        if (error instanceof UserException user) {
            StackTraceElement[] trace = user.getStackTrace();
            return ": " + user.key()
                    + (trace.length > 0 ? " (" + trace[0].getFileName() + ":" + trace[0].getLineNumber() + ")" : "");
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
            case FileSystemException file -> Optional.ofNullable(file.getReason())
                    .filter(reason -> isFromSystem(file) || SYSTEM.contains(reason));
            // Any code can create these errors with any message, so the type alone does not make it harmless.
            case NullPointerException e -> find(NULL_POINTER, message);
            case IndexOutOfBoundsException e -> find(INDEX, message);
            case ClassCastException e -> find(CLASS_CAST, message);
            case MissingResourceException e -> find(MISSING_TEXT, message);
            case NoClassDefFoundError e -> find(MISSING_CLASS, message);
            case OutOfMemoryError e -> find(MEMORY, message);
            default -> find(CODE, message).or(() -> Optional.of(message).filter(SYSTEM::contains));
        };
    }

    /**
     * Whether Java has created the error from an error of the operating system. Its reason is then a text of the
     * system, which can be in any language, so there is no list of them.
     */
    private static boolean isFromSystem(FileSystemException error) {
        return Stream.of(error.getStackTrace())
                .limit(1)
                .map(StackTraceElement::getClassName)
                .anyMatch(Set.of("sun.nio.fs.UnixException", "sun.nio.fs.WindowsException")::contains);
    }

    /**
     * Returns only the part that the pattern describes, which must be at the start of the message.
     */
    private static Optional<String> find(Pattern pattern, String message) {
        return Optional.of(pattern.matcher(message))
                .filter(Matcher::lookingAt)
                .map(Matcher::group);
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
