package io.github.justedlev.spawnkeeper.files;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.server.LaunchCommand;
import io.github.justedlev.spawnkeeper.server.LogScope;
import io.github.justedlev.spawnkeeper.ui.Texts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.MissingResourceException;
import java.util.Set;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LogSystemTest {

    /**
     * The time at the start of each line.
     */
    private static final String START = "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}(?:Z|[+-]\\d\\d:\\d\\d) ";
    private static final String ARCHIVE = "spawnkeeper-(\\d{4}-\\d\\d-\\d\\d)-(\\d{1,9})\\.log\\.gz";
    private static final String FULL = "spawnkeeper-\\d{4}-\\d\\d-\\d\\d-\\d{1,9}\\.log";
    private static final Logger LOG = LoggerFactory.getLogger(LogSystemTest.class);

    @TempDir
    Path directory;

    private LogFile file;

    @AfterEach
    void stop() {
        if (file != null) {
            file.close();
        }
    }

    private void start(String settings) {
        file = LogFile.start(directory, settings);
    }

    private String log() throws IOException {
        return file.read();
    }

    private static void onThread(String name, Runnable work) throws InterruptedException {
        Thread thread = new Thread(work, name);
        thread.start();
        thread.join();
    }

    @Test
    void writesPattern() throws Exception {
        start("");
        onThread("main", () -> LOG.info("Ready"));
        onThread("JavaFX Application Thread", () -> LOG.warn("Careful"));
        long process = ProcessHandle.current().pid();
        List<String> lines = log().lines().toList();
        assertTrue(
                lines.get(0).matches(START + " INFO " + process + " --- \\[           main] "
                        + "i\\.g\\.j\\.s\\.f\\.LogSystemTest {18}: Ready"), lines.get(0)
        );
        // Names of threads that are too long lose their beginning.
        assertTrue(
                lines.get(1).matches(START + " WARN " + process + " --- \\[lication Thread] "
                        + "i\\.g\\.j\\.s\\.f\\.LogSystemTest {18}: Careful"), lines.get(1)
        );
        assertEquals(2, lines.size());
    }

    /**
     * Starts again with other settings, which must replace all of the earlier ones.
     */
    @Test
    void passesSettingsToLogback() {
        start("");
        assertProperties("INFO", "latest.log", "1048576", "30", "20971520");
        stop();
        start("logging.level=WARN\nlogging.file-name=other.log\nlogging.file-size-kb=65\n"
                + "logging.history-days=7\nlogging.total-size-mb=11\n");
        assertProperties("WARN", "other.log", "66560", "7", "11534336");
    }

    private static void assertProperties(String... expected) {
        assertEquals(
                List.of(expected), Stream.of("level", "file-name", "file-size", "history-days", "total-size")
                        .map(name -> System.getProperty("spawnkeeper.logging." + name))
                        .toList()
        );
    }

    @Test
    void writesOnlyChosenLevels() throws IOException {
        start("logging.level=warn");
        LOG.debug("detail");
        LOG.info("event");
        LOG.warn("warning");
        LOG.error("Unexpected error", new IllegalStateException());
        assertFalse(log().contains("detail") || log().contains("event"), log());
        assertTrue(log().contains("  WARN "), log());
        assertTrue(log().contains(" ERROR "), log());
        stop();
        start("logging.level=DEBUG");
        LOG.debug("detail");
        assertTrue(log().contains(" DEBUG "), log());
        stop();
        start("");
        LOG.debug("another");
        assertFalse(log().contains("another"), log());
    }

    @Test
    void keepsMessageInOneLine() throws IOException {
        start("");
        LOG.info("first\nsecond\r\n2026-01-01T00:00:00.000Z  INFO forged\u001b[31m");
        List<String> lines = log().lines().toList();
        assertEquals(1, lines.size());
        assertTrue(
                lines.getFirst().endsWith(": first\\nsecond\\r\\n2026-01-01T00:00:00.000Z  INFO forged[31m"),
                lines.getFirst()
        );
    }

    /**
     * The id comes from a file that the user can change.
     */
    private static ServerProfile server(String id) {
        return new ServerProfile(id, "Anna", "Anna", "server.jar", 512, 512, "", "", "", false, false, false);
    }

    /**
     * What a message looks like in the console. The tests themselves have no terminal, so they choose the colors.
     */
    private static String console(String pattern, Runnable work) throws JoranException {
        String property = "spawnkeeper.logging.console";
        PrintStream errors = System.err;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        System.setProperty(property, pattern);
        System.setErr(new PrintStream(output, true, StandardCharsets.UTF_8));
        try {
            JoranConfigurator configurator = new JoranConfigurator();
            configurator.setContext(context);
            configurator.doConfigure(LogSystem.class.getResource("/logback.xml"));
            work.run();
        } finally {
            System.setErr(errors);
            System.clearProperty(property);
            context.reset();
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    @Test
    void namesServerBeforeMessage() throws IOException {
        start("");
        try (var _ = LogScope.of(server("3f2a9c1e-0000"))) {
            LOG.info("ready, {}", "$1");
        }
        LOG.info("Ready");
        List<String> lines = log().lines().toList();
        String logger = "LogSystemTest" + " ".repeat(18);
        assertTrue(lines.get(0).endsWith(logger + ": Server 3f2a9c1e: ready, $1"), lines.get(0));
        assertTrue(lines.get(1).endsWith(logger + ": Ready"), lines.get(1));
    }

    @Test
    void colorsOnlyLevelAndLoggerInConsole() throws JoranException {
        Runnable work = () -> {
            LOG.info("first");
            try (var _ = LogScope.of(server("3f2a9c1e"))) {
                LOG.error("second", new IOException("private"));
            }
        };
        String colored = console("colored", work);
        List<String> lines = colored.lines().toList();
        String logger = "\u001b\\[36mi\\.g\\.j\\.s\\.f\\.LogSystemTest {17}\u001b\\[0;39m : ";
        assertTrue(
                lines.get(0).matches(START + "\u001b\\[34m INFO\u001b\\[0;39m .* --- \\[.{15}] " + logger + "first"),
                colored
        );
        assertTrue(
                lines.get(1).matches(
                        START + "\u001b\\[1;31mERROR\u001b\\[0;39m .* --- \\[.{15}] " + logger
                                + "Server 3f2a9c1e: second"), colored
        );
        assertEquals("java.io.IOException (message left out)", lines.get(2));
        assertFalse(colored.contains("private"), colored);
        // Otherwise both are the same.
        String plain = console("plain", work);
        assertFalse(plain.contains("\u001b"), plain);
        assertEquals(withoutTime(plain), withoutTime(colored.replaceAll("\u001b\\[[\\d;]*m", "")));
    }

    private static List<String> withoutTime(String text) {
        return text.lines()
                .filter(line -> !line.startsWith("\tat "))
                .map(line -> line.replaceFirst("^" + START, ""))
                .toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "colored"})
    void consoleKeepsTextHarmless(String pattern) throws JoranException {
        String text = console(
                pattern, () -> {
                    // A server never has such a name in the log, but the pattern must not depend on it.
                    try (var _ = MDC.putCloseable("server", "Server a\r\nb\u001b[2J")) {
                        LOG.info("first\nsecond\r\u001b[31m\u009b31m\u0085\u007f");
                    }
                }
        );
        assertEquals(1, text.lines().count(), text);
        assertTrue(text.endsWith(" : Server a\\r\\nb[2J: first\\nsecond\\r[31m31m" + System.lineSeparator()), text);
    }

    /**
     * The program {@code script} gives the process a terminal. Only the error stream decides, because the log uses it.
     */
    @EnabledOnOs(OS.LINUX)
    @ParameterizedTest
    @CsvSource({
            "TERM=xterm, '', true",
            "TERM=xterm NO_COLOR=, '', true",
            "TERM=xterm NO_COLOR=1, '', false",
            "TERM=dumb, '', false",
            "-u TERM, '', false",
            "TERM=xterm, 2> errors.txt, false",
            "TERM=xterm, 2>&1 | cat, false"
    })
    void usesColorsOnlyInTerminal(String environment, String redirection, boolean colors) throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/script")), "The program script is not installed");
        String command = "env -u NO_COLOR " + environment + " \"$JAVA\" -Xmx128m -cp \"$CLASSES\" '"
                + ConsoleProcess.class.getName() + "' data " + redirection;
        ProcessBuilder builder = new ProcessBuilder("/usr/bin/script", "-qec", command, "/dev/null")
                .directory(directory.toFile()).redirectErrorStream(true).redirectInput(new File("/dev/null"));
        builder.environment().put("SHELL", "/bin/sh");
        builder.environment().put("JAVA", LaunchCommand.defaultJava());
        builder.environment().put("CLASSES", System.getProperty("java.class.path"));
        Process process = builder.start();
        String output;
        try (InputStream input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            process.destroyForcibly().waitFor();
        }
        if (redirection.contains("errors.txt")) {
            output += Files.readString(directory.resolve("errors.txt"));
        }
        assertTrue(output.contains(": before") && output.contains(": Server 3f2a9c1e: after"), output);
        assertEquals(colors, output.contains("\u001b[34m INFO\u001b[0;39m"), output);
        assertEquals(colors, output.contains("\u001b"), output);
        String log = Files.readString(directory.resolve("data/latest.log"));
        assertTrue(log.contains(": Server 3f2a9c1e: after"), log);
        assertFalse(log.contains("\u001b"), log);
    }

    /**
     * Logs like the application: first only to the console, and then also to the file.
     */
    static final class ConsoleProcess {

        public static void main(String[] arguments) {
            LogSystem.startConsole();
            LOG.info("before");
            LogSystem.start(Path.of(arguments[0]).toAbsolutePath(), Configuration.defaults().logging());
            try (var _ = LogScope.of(server("3f2a9c1e"))) {
                LOG.info("after");
            }
        }
    }

    @Test
    void logsShownErrorsWithStackTrace() throws IOException {
        Path data = directory.resolve("100% new/data");
        file = LogFile.start(data);
        IOException error = new IOException("private", new IllegalStateException("private"));
        error.addSuppressed(new AccessDeniedException("private"));
        new Texts("en").describe(error);
        String log = log();
        List<String> lines = log.lines().toList();
        assertTrue(lines.get(0).matches(START + "ERROR .* i\\.g\\.j\\.s\\.u\\.Texts +: Unexpected error"), log);
        assertEquals("java.io.IOException (message left out)", lines.get(1));
        assertTrue(
                lines.get(2).startsWith("\tat " + LogSystemTest.class.getName() + ".logsShownErrorsWithStackTrace("),
                log
        );
        assertTrue(log.contains("\tSuppressed: java.nio.file.AccessDeniedException"), log);
        assertTrue(log.contains("Caused by: java.lang.IllegalStateException (message left out)"), log);
        assertFalse(log.contains("private"), log);
    }

    @Test
    void logsUserProblemsWithoutDetails() throws IOException {
        start("");
        new Texts("en").describe(new UserException("error.java.missing", "/home/player/java"));
        String log = log();
        // The class that found the problem, and not the one that shows it.
        assertTrue(log.contains(": The user can solve this problem: error.java.missing (LogSystemTest.java:"), log);
        assertTrue(log.contains(" INFO "), log);
        assertFalse(log.contains("/home/player/java"), log);
        assertFalse(log.contains("\tat "), log);
    }

    /**
     * Real errors of the application whose messages contain private data.
     */
    @Test
    void leavesPrivateDataOut() throws Exception {
        start("logging.level=DEBUG");
        Path properties = directory.resolve("Anna/server.properties");
        Files.createDirectories(properties.getParent());
        Files.writeString(properties, "rcon.password=hunter2\\uZZZZ\n");
        logFailure(() -> PropertiesFile.read(properties));
        logFailure(() -> new ProcessBuilder(directory.resolve("Anna/java").toString()).start());
        logFailure(() -> Files.newInputStream(directory.resolve("Anna/missing")));
        logFailure(() -> new ObjectMapper().readValue("{\"minRamMb\": \"hunter2\"}", ServerProfile.class));
        logFailure(() -> Path.of("hunter2\0"));
        LOG.error("Unexpected error", new IOException("HTTP 503: https://Anna:hunter2@192.0.2.7/"));
        LOG.warn("Failed", new UserException("error.jar.missing", "Anna"));
        String log = log();
        for (String secret : List.of("hunter2", "Anna", "192.0.2.7", directory.getFileName().toString())) {
            assertFalse(log.contains(secret), log);
        }
        // What helps to find the reason stays.
        assertTrue(log.contains("java.nio.file.NoSuchFileException"), log);
        assertTrue(Pattern.compile("error(=|: )2").matcher(log).find(), log);
        assertTrue(log.contains("java.io.IOException: HTTP 503"), log);
        assertTrue(log.contains(": Failed: error.jar.missing (LogSystemTest.java:"), log);
    }

    private static void logFailure(Executable work) {
        LOG.error("Unexpected error", assertThrows(Exception.class, work));
    }

    @Test
    void keepsHarmlessMessages() {
        assertEquals(
                "java.nio.file.FileSystemException: The disk is full",
                SafeThrowableConverter.describe(fromSystem(
                        new FileSystemException("/home/player", null, "The disk is full")))
        );
        assertEquals(
                "java.io.IOException: No space left on device",
                SafeThrowableConverter.describe(new IOException("No space left on device"))
        );
        assertEquals(
                "java.lang.NullPointerException (message left out)",
                SafeThrowableConverter.describe(new NullPointerException("name"))
        );
        assertEquals("java.io.IOException", SafeThrowableConverter.describe(new IOException()));
        assertEquals("error.eula", SafeThrowableConverter.describe(new UserException("error.eula")));
    }

    /**
     * Looks like an error that Java has created from one of the system, which can be in any language.
     */
    private static FileSystemException fromSystem(FileSystemException error) {
        error.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("sun.nio.fs.WindowsException", "translateToIOException", null, -1)
        });
        return error;
    }

    /**
     * Errors that Java itself creates, so that a new version of Java with other messages is noticed.
     */
    @Test
    void keepsMessagesOfJava() throws Exception {
        String missing = null;
        Object text = "text";
        int[] numbers = new int[2];
        String[] names = new String[1];
        assertKept(assertThrows(NullPointerException.class, () -> missing.length()));
        assertKept(assertThrows(NullPointerException.class, () -> names[0].length()));
        assertKept(assertThrows(NullPointerException.class, () -> System.out.println(((int[]) null).length)));
        assertKept(assertThrows(IndexOutOfBoundsException.class, () -> numbers[3]++));
        assertKept(assertThrows(IndexOutOfBoundsException.class, () -> List.of(1, 2, 3).get(5)));
        assertKept(assertThrows(IndexOutOfBoundsException.class, () -> new ArrayList<>().get(-1)));
        assertKept(assertThrows(IndexOutOfBoundsException.class, () -> "text".substring(3, 1)));
        assertKept(assertThrows(IndexOutOfBoundsException.class, () -> "text".charAt(9)));
        assertKept(assertThrows(
                IndexOutOfBoundsException.class, () -> System.arraycopy(numbers, 0, new int[1], 0, 2)));
        assertKept(assertThrows(ClassCastException.class, () -> Integer.class.cast(text)));
        assertKept(assertThrows(MissingResourceException.class, () -> new Texts("en").get("error.unknown-key")));
        assertKept(assertThrows(OutOfMemoryError.class, () -> System.out.println(new long[Integer.MAX_VALUE].length)));
        assertEquals(
                "java.lang.ClassCastException: class java.lang.String cannot be cast to class java.lang.Integer",
                SafeThrowableConverter.describe(
                        assertThrows(ClassCastException.class, () -> System.out.println((Integer) text)))
        );
        for (String message : List.of(
                "org/example/Missing", "Could not initialize class org.example.Broken$Part",
                "org/example/A (wrong name: org/example/B)"
        )) {
            assertKept(new NoClassDefFoundError(message));
        }
    }

    private static void assertKept(Throwable error) {
        assertEquals(error.getClass().getName() + ": " + error.getMessage(), SafeThrowableConverter.describe(error));
    }

    @Test
    void keepsReasonOfSystem() throws IOException {
        Path existing = Files.writeString(directory.resolve("file"), "text");
        FileSystemException error;
        // Windows does not delete an open file, and Linux finds no folder in a file.
        try (RandomAccessFile _ = new RandomAccessFile(existing.toFile(), "r")) {
            error = assertThrows(
                    FileSystemException.class,
                    () -> Files.delete(OS.WINDOWS.isCurrentOs() ? existing : existing.resolve("child"))
            );
        }
        assertEquals(
                FileSystemException.class.getName() + ": " + error.getReason(), SafeThrowableConverter.describe(error)
        );
    }

    /**
     * The marker is in every place where text that Spawnkeeper has not written can come from.
     */
    @Test
    void leavesArbitraryTextOut() throws Exception {
        String marker = "Marker7";
        Path data = directory.resolve(marker);
        startSmall(data, "logging.level=DEBUG");
        List<Throwable> errors = new ArrayList<>();
        for (String text : List.of(
                marker, "/home/" + marker + "/world", "C:\\Users\\" + marker, "https://" + marker + "@192.0.2.7/",
                "HTTP 503: " + marker, "error=5, " + marker, "Cannot invoke " + marker, "Index 5 " + marker,
                "No space left on device " + marker, "first\n\tat " + marker + ".main(" + marker + ".java:1)"
        )) {
            errors.addAll(List.of(
                    new Exception(text), new IOException(text), new UncheckedIOException(new IOException(text)),
                    new IllegalArgumentException(text), new NullPointerException(text),
                    new IndexOutOfBoundsException(text), new ClassCastException(text),
                    new MissingResourceException(text, text, text), new NoClassDefFoundError(text),
                    new OutOfMemoryError(text), new FileSystemException(text, text, text),
                    new AccessDeniedException(text), new UserException("error.jar.missing", text)
            ));
        }
        Texts texts = new Texts("en");
        ServerProfile server = server(marker);
        for (Throwable error : errors) {
            Exception outer = new Exception(marker, error);
            outer.addSuppressed(new IOException(marker, error));
            Exception cycle = new Exception(marker);
            cycle.initCause(new IllegalStateException(marker, cycle));
            outer.addSuppressed(cycle);
            onThread(
                    marker, () -> {
                        try (var _ = LogScope.of(server)) {
                            LOG.error("Failed", outer);
                            LOG.warn("Failed: {}", SafeThrowableConverter.describe(error));
                            texts.describe(error);
                        }
                    }
            );
        }
        onThread(
                marker, () -> {
                    throw new IllegalStateException(marker);
                }
        );
        Configuration.load(Files.writeString(
                directory.resolve("wrong.properties"),
                marker + "=1\nlogging.level=" + marker + "\nservice.paper.url=http://" + marker + "\n"
        )).problems().forEach(LOG::warn);
        stopSmall();

        List<Path> archives = archives(data);
        assertTrue(archives.size() > 2, archives::toString);
        List<String> lines = new ArrayList<>(Files.readAllLines(data.resolve("latest.log")));
        for (Path archive : archives) {
            lines.addAll(read(archive));
        }
        assertEquals(List.of(), lines.stream().filter(line -> line.contains(marker)).toList());
        String log = String.join("\n", lines);
        for (String useful : List.of(
                "[          other] ", ": Server (unusual id): Failed", "java.io.IOException: HTTP 503\n",
                "java.io.IOException: error=5\n", "Caused by: java.io.IOException (message left out)", "Suppressed: ",
                "CIRCULAR REFERENCE", ": Uncaught exception", "error.jar.missing",
                "\tat " + LogSystemTest.class.getName(),
                "logging.level must be ERROR", "service.paper.url must be", "unknown settings: 1"
        )) {
            assertTrue(log.contains(useful), useful);
        }
    }

    @Test
    void namesServerOfShownError() throws IOException {
        start("");
        Texts texts = new Texts("ru");
        IOException error = new IOException("private");
        String shown = texts.describe(error);
        assertEquals(shown, texts.describe(server("3f2a9c1e-0000"), error));
        // The user still sees the message.
        assertTrue(shown.contains("private"), shown);
        assertTrue(log().contains(": Server 3f2a9c1e: Unexpected error"), log());
        assertFalse(log().contains("private"), log());
    }

    @Test
    void logsErrorThatCausesItself() throws IOException {
        start("");
        Exception first = new Exception();
        first.initCause(new RuntimeException(first));
        LOG.error("Unexpected error", first);
        assertTrue(log().contains("CIRCULAR REFERENCE"), log());
    }

    @Test
    void logsUncaughtExceptions() throws Exception {
        start("");
        onThread(
                "worker", () -> {
                    throw new StackOverflowError();
                }
        );
        String log = log();
        assertTrue(log.contains("[          other] "), log);
        assertTrue(log.contains(": Uncaught exception"), log);
        assertTrue(log.contains("java.lang.StackOverflowError"), log);
    }

    @Test
    void keepsMessagesOfLibrariesOut() throws IOException {
        start("logging.level=DEBUG");
        LoggerFactory.getLogger("org.example.Library").error("library");
        assertFalse(log().contains("library"), log());
    }

    /**
     * Starts the log with small files, so that the messages of a test fill several of them.
     */
    private void startSmall(Path data, String settings) throws IOException {
        Path file = Files.writeString(directory.resolve("test.properties"), settings);
        Configuration.Loaded loaded = Configuration.load(file);
        assertEquals(List.of(), loaded.problems());
        this.file = new LogFile(data);
        separateDeletions();
        LogSystem.start(data, loaded.configuration().logging(), 2000);
    }

    private static void logMessages(int from, int to) {
        for (int i = from; i < to; i++) {
            LOG.info("message " + i);
        }
    }

    /**
     * Lets Logback delete archives one after another. These tests fill files much faster than the application, and
     * Logback can delete the wrong archives if two deletions overlap.
     */
    private static void separateDeletions() {
        for (ThreadPoolExecutor executor : executors()) {
            executor.setCorePoolSize(1);
            executor.setMaximumPoolSize(1);
        }
    }

    /**
     * Waits until all files are compressed and deleted. Logback itself waits only for the last ones.
     */
    private void stopSmall() throws Exception {
        for (ThreadPoolExecutor executor : executors()) {
            // There is only one thread, so this runs after everything else.
            executor.submit(() -> {
            }).get();
        }
        stop();
    }

    private static List<ThreadPoolExecutor> executors() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        return List.of(
                (ThreadPoolExecutor) context.getExecutorService(),
                (ThreadPoolExecutor) context.getAlternateExecutorService()
        );
    }

    /**
     * The numbers of the messages in the full files, from the oldest to the newest, and in the current file.
     */
    private static List<Integer> messages(Path data, String name) throws IOException {
        List<String> lines = new ArrayList<>();
        for (Path archive : archives(data)) {
            lines.addAll(read(archive));
        }
        lines.addAll(Files.readAllLines(data.resolve(name)));
        return numbersOf(lines);
    }

    private static List<Integer> numbersOf(List<String> lines) {
        return lines.stream()
                .map(line -> Integer.valueOf(line.replaceFirst(".*: message ", "")))
                .toList();
    }

    private static List<String> read(Path archive) throws IOException {
        try (InputStream input = new GZIPInputStream(Files.newInputStream(archive))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static List<Path> archives(Path data) throws IOException {
        try (Stream<Path> list = Files.list(data)) {
            // The names contain the date first, and a test can run at midnight.
            return list.filter(path -> path.getFileName().toString().matches(ARCHIVE))
                    .sorted(Comparator.comparing(LogSystemTest::date).thenComparingInt(LogSystemTest::number))
                    .toList();
        }
    }

    private static String date(Path archive) {
        return archive.getFileName().toString().replaceFirst(ARCHIVE, "$1");
    }

    private static int number(Path archive) {
        return Integer.parseInt(archive.getFileName().toString().replaceFirst(ARCHIVE, "$2"));
    }

    private static List<Integer> numbers(int from, int to) {
        return IntStream.range(from, to).boxed().toList();
    }

    private static Set<String> names(Path data) throws IOException {
        try (Stream<Path> list = Files.list(data)) {
            return list.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private static String archive(int daysAgo, int number) {
        return "spawnkeeper-" + LocalDate.now().minusDays(daysAgo) + "-" + number + ".log.gz";
    }

    @Test
    void compressesFullFiles() throws Exception {
        startSmall(directory, "");
        logMessages(0, 100);
        stopSmall();
        assertEquals(numbers(0, 100), messages(directory, "latest.log"));
        assertTrue(Files.size(directory.resolve("latest.log")) < 4000);
        List<Path> archives = archives(directory);
        assertTrue(archives.size() > 2, archives::toString);
        // Nothing else is left.
        assertEquals(archives.size() + 2, names(directory).size());
    }

    @Test
    void continuesNumbersAfterRestart() throws Exception {
        for (int i = 0; i < 100; i += 50) {
            startSmall(directory, "");
            logMessages(i, i + 50);
            stopSmall();
        }
        assertEquals(numbers(0, 100), messages(directory, "latest.log"));
    }

    @Test
    void newDayStartsNewFile() throws Exception {
        write("latest.log", "2026-01-15T12:00:00.000Z  INFO : message 0\n");
        Files.setLastModifiedTime(
                directory.resolve("latest.log"), FileTime.from(Instant.now().minus(Duration.ofHours(48)))
        );
        startSmall(directory, "");
        logMessages(1, 2);
        stopSmall();
        // The name contains the day of the messages.
        assertEquals(List.of(directory.resolve(archive(2, 0))), archives(directory));
        assertEquals(List.of(0, 1), messages(directory, "latest.log"));
    }

    /**
     * These characters have a special meaning in the names of files, or for Logback.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {"spawnkeeper.log", "log", "100%i %d [a+b] (c)$&d^.log", "$1.log", "$$.log", "my.log.gz", "00",
                    "latest.log.1"}
    )
    void archivesFileWithOtherName(String name) throws Exception {
        archivesFile(directory.resolve("data"), name);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"100%", "100% ${new}", "$$ $1", "%d{yyyy} %i", "{new} (1)", "[a+b] 'c' ^", "C%3A%%", "a, b"}
    )
    void archivesFileInOtherFolder(String name) throws Exception {
        archivesFile(directory.resolve(name), "latest.log");
    }

    private void archivesFile(Path data, String name) throws Exception {
        Files.createDirectories(data);
        startSmall(data, "logging.file-name=" + name);
        logMessages(0, 100);
        stopSmall();
        assertTrue(archives(data).size() > 2, () -> archivesText(data));
        assertEquals(numbers(0, 100), messages(data, name));
        // Deletes old archives there too.
        Files.writeString(data.resolve(archive(40, 0)), "old");
        startSmall(data, "logging.file-name=" + name);
        logMessages(0, 25);
        stopSmall();
        assertFalse(Files.exists(data.resolve(archive(40, 0))));
    }

    private static String archivesText(Path data) {
        return assertDoesNotThrow(() -> names(data)).toString();
    }

    /**
     * Logback cannot use such a path. The application must work without the file then.
     */
    @ParameterizedTest
    @ValueSource(strings = {"a{b", "a}b"})
    void worksInFolderWithSingleBrace(String name) throws Exception {
        Path data = directory.resolve(name);
        assertDoesNotThrow(() -> startSmall(data, ""));
        assertDoesNotThrow(() -> logMessages(0, 100));
        assertFalse(Files.exists(Path.of("${spawnkeeper.logging.directory}")));
    }

    @Test
    void deletesOldArchives() throws Exception {
        for (int days : List.of(1, 9, 10, 11, 12, 40)) {
            write(archive(days, 0), "old");
        }
        // A full file whose compression was interrupted.
        write(archive(11, 1).replace(".gz", ""), "old");
        startSmall(directory, "logging.history-days=10");
        // Enough for one full file.
        logMessages(0, 25);
        stopSmall();
        assertEquals(
                Set.of(
                        archive(0, 0), archive(1, 0), archive(9, 0), archive(10, 0), "latest.log", "test.properties"
                ), names(directory)
        );
    }

    @Test
    void limitsSizeOfAllArchives() throws Exception {
        for (String name : List.of(archive(1, 10), archive(1, 9), archive(2, 0), archive(3, 0))) {
            try (RandomAccessFile file = new RandomAccessFile(directory.resolve(name).toFile(), "rw")) {
                file.setLength(4 * 1024 * 1024);
            }
        }
        startSmall(directory, "logging.total-size-mb=10");
        logMessages(0, 25);
        stopSmall();
        assertEquals(
                Set.of(archive(0, 0), archive(1, 10), archive(1, 9), "latest.log", "test.properties"),
                names(directory)
        );
    }

    @Test
    void leavesOtherFilesAlone() throws Exception {
        String old = archive(40, 1).replace(".log.gz", "");
        Set<String> others = Set.of(
                "spawnkeeper.0.log", "spawnkeeper.1.log", "latest.log.1", "latest.log.9", "latest.log.1.gz",
                old.replace("spawnkeeper-", "") + ".log.gz", old.replace("spawnkeeper", "other") + ".log.gz",
                "x" + old + ".log.gz", "spawnkeeper-1.log.gz", old.replaceFirst("-1$", "") + ".log.gz",
                old + " (2).log.gz", old + " - Copy.log.gz", old + ".log.gz.bak", old + ".log.txt", old + ".zip"
        );
        for (String other : others) {
            write(other, "user");
        }
        startSmall(directory, "logging.history-days=1");
        logMessages(0, 100);
        stopSmall();
        for (String other : others) {
            assertEquals("user", Files.readString(directory.resolve(other)), other);
        }
        assertEquals(others.size() + archives(directory).size() + 2, names(directory).size());
    }

    /**
     * The process ended during the compression, so the full file is still there, next to a part of its archive.
     */
    @Test
    void keepsLogOfInterruptedCompression() throws Exception {
        String interrupted = archive(0, 3).replace(".gz", "");
        write(interrupted, "older messages");
        write(interrupted + ".gz", "damaged");
        startSmall(directory, "");
        logMessages(0, 100);
        stopSmall();
        assertEquals("older messages", Files.readString(directory.resolve(interrupted)));
        assertEquals("damaged", Files.readString(directory.resolve(interrupted + ".gz")));
    }

    private void write(String name, String text) throws IOException {
        Files.writeString(directory.resolve(name), text);
    }

    /**
     * Nothing waits for the compression.
     */
    @ParameterizedTest
    @ValueSource(strings = {"halt", "exit"})
    void endOfProcessLosesNoMessages(String end) throws Exception {
        Path errors = directory.resolve("errors.txt");
        Path data = directory.resolve("data");
        Path settings = Files.writeString(directory.resolve("settings.properties"), "");
        Process process = new ProcessBuilder(
                LaunchCommand.defaultJava(), "-Xmx128m", "-cp", System.getProperty("java.class.path"),
                EndingProcess.class.getName(), data.toString(), settings.toString(), end
        ).redirectError(errors.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        } finally {
            process.destroyForcibly().waitFor();
        }
        assertEquals(3, process.exitValue(), Files.readString(errors));
        // Each full file is an archive or, if its compression was interrupted, still there next to a damaged archive.
        List<String> lines = new ArrayList<>(Files.readAllLines(data.resolve("latest.log")));
        for (String name : names(data)) {
            Path path = data.resolve(name);
            if (name.matches(FULL)) {
                lines.addAll(Files.readAllLines(path));
            } else if (name.matches(ARCHIVE) && !Files.exists(data.resolve(name.replace(".gz", "")))) {
                lines.addAll(read(path));
            }
        }
        List<Integer> messages = numbersOf(lines).stream().sorted().toList();
        assertTrue(messages.size() > EndingProcess.MESSAGES, messages::toString);
        assertEquals(numbers(0, messages.size()), messages);
    }

    /**
     * Writes messages and ends right after a file is full, usually while it is still being compressed.
     */
    static final class EndingProcess {

        static final int MESSAGES = 1000;

        public static void main(String[] arguments) throws IOException {
            separateDeletions();
            LogSystem.start(
                    Path.of(arguments[0]), Configuration.load(Path.of(arguments[1])).configuration().logging(), 20_000
            );
            Path file = Path.of(arguments[0], "latest.log");
            if (arguments[2].equals("halt")) {
                logMessages(0, MESSAGES);
                fill(file);
                Runtime.getRuntime().halt(3);
            }
            // As when the servers are stopped, which can fill a file while Java shuts down.
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                logMessages(MESSAGES / 2, MESSAGES);
                assertDoesNotThrow(() -> fill(file));
            }));
            logMessages(0, MESSAGES / 2);
            System.exit(3);
        }

        private static void fill(Path file) throws IOException {
            long previous = 0;
            for (int i = MESSAGES; Files.size(file) > previous; i++) {
                previous = Files.size(file);
                LOG.info("message " + i);
            }
        }
    }

    @Test
    void writesToFileWithChosenName() throws IOException {
        start("logging.file-name=my log.txt");
        LOG.info("Ready");
        assertTrue(Files.readString(directory.resolve("my log.txt")).endsWith(": Ready" + System.lineSeparator()));
        assertFalse(Files.exists(directory.resolve("latest.log")));
    }

    @Test
    void continuesFileInOldFormat() throws IOException {
        String old = "2026-01-15 12:00:00 INFO Spawnkeeper 1.0.0\n";
        Files.writeString(directory.resolve("latest.log"), old);
        start("");
        LOG.info("first");
        stop();
        start("");
        LOG.info("second");
        assertTrue(log().startsWith(old), log());
        assertTrue(log().contains(": first") && log().contains(": second"), log());
    }

    @Test
    void worksWithoutFile() throws IOException {
        Path blocked = Files.createFile(directory.resolve("file"));
        file = new LogFile(directory);
        assertDoesNotThrow(() -> LogSystem.start(blocked, Configuration.defaults().logging()));
        assertDoesNotThrow(() -> LOG.error("Unexpected error", new IOException("test")));
        assertDoesNotThrow(() -> LOG.info("test"));
    }

    @Test
    void consoleLeavesFilesAlone() throws IOException {
        file = new LogFile(directory);
        LogSystem.startConsole();
        LOG.error("before");
        try (Stream<Path> list = Files.list(directory)) {
            assertEquals(List.of(), list.toList());
        }
        start("");
        LOG.info("reserved");
        LogSystem.startConsole();
        LOG.error("after");
        assertTrue(log().endsWith(": reserved" + System.lineSeparator()), log());
        assertEquals(1, log().lines().count());
        // Windows can only delete the file after it is closed.
        Files.delete(directory.resolve("latest.log"));
    }
}
