package io.github.justedlev.spawnhelm.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.server.LogScope;
import io.github.justedlev.spawnhelm.ui.Texts;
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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.MissingResourceException;
import java.util.Set;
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
    private static final String ARCHIVE = "spawnhelm-(\\d{4}-\\d\\d-\\d\\d)-(\\d{1,9})\\.log\\.gz";
    /**
     * Stands for private data.
     */
    private static final String MARKER = "Marker225";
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
                        + "i\\.g\\.j\\.s\\.f\\.LogSystemTest {18}: Ready"),
                lines.get(0)
        );
        // Names of threads that are too long lose their beginning.
        assertTrue(
                lines.get(1).matches(START + " WARN " + process + " --- \\[lication Thread] "
                        + "i\\.g\\.j\\.s\\.f\\.LogSystemTest {18}: Careful"),
                lines.get(1)
        );
        assertEquals(2, lines.size());
    }

    /**
     * The name of a thread can come from a library or contain data of the user.
     */
    @Test
    void writesOnlyKnownThreadNames() throws Exception {
        start("");
        List<String> known = List.of(
                "main",
                "JavaFX-Launcher",
                "background",
                "heavy-work",
                "server-output",
                "server-input",
                "resource-usage",
                "backup-schedule",
                "log-archives",
                "shutdown",
                "shutdown-hook",
                "Thread-12"
        );
        for (String name : known) {
            onThread(name, () -> LOG.info("known"));
        }
        List<String> unknown = List.of(MARKER, "main " + MARKER, MARKER + "\nmain", "Thread-" + MARKER, "");
        for (String name : unknown) {
            onThread(name, () -> LOG.info("unknown"));
        }
        List<String> expected = Stream.concat(known.stream(), unknown.stream().map(name -> "other"))
                .map(name -> "[%15s]".formatted(name))
                .toList();
        List<String> lines = log().lines().toList();
        assertEquals(expected.size(), lines.size(), log());
        IntStream.range(0, expected.size())
                .forEach(i -> assertTrue(lines.get(i).contains(expected.get(i)), lines.get(i)));
        assertFalse(log().contains(MARKER), log());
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
        LOG.info("first\nsecond\r\n2026-01-01T00:00:00.000Z  INFO forged\u001b[31m\u0085\u2028\u2029");
        List<String> lines = log().lines().toList();
        assertEquals(1, lines.size());
        assertTrue(
                lines.getFirst().endsWith(": first\\nsecond\\r\\n2026-01-01T00:00:00.000Z  INFO forged[31m"),
                lines.getFirst()
        );
    }

    private static ServerProfile server() {
        String id = "3f2a9c1e-0000-4000-8000-000000000000";
        return new ServerProfile(id, MARKER, MARKER, "server.jar", 512, 512, "", "", "", false, false, false);
    }

    @Test
    void namesServerBeforeMessage() throws IOException {
        start("");
        try (var _ = LogScope.of(server()); var _ = MDC.putCloseable("other", MARKER)) {
            LOG.info("ready, {}", "$1");
        }
        LOG.info("Ready");
        List<String> lines = log().lines().toList();
        String logger = " i.g.j.s.f.LogSystemTest" + " ".repeat(18);
        assertTrue(lines.get(0).endsWith(logger + ": Server 3f2a9c1e: ready, $1"), lines.get(0));
        assertTrue(lines.get(1).endsWith(logger + ": Ready"), lines.get(1));
        assertFalse(log().contains(MARKER), log());
    }

    /**
     * Only {@link LogScope} should set it, but any code can.
     */
    @Test
    void keepsContextInOneLine() throws IOException {
        start("");
        try (var _ = MDC.putCloseable("server", "a\r\nb\u001b[31m")) {
            LOG.info("first");
        }
        assertEquals(1, log().lines().count(), log());
        assertTrue(log().stripTrailing().endsWith(": a\\r\\nb[31m: first"), log());
    }

    /**
     * The program {@code script} gives the process a terminal. Only its error stream counts, because the log uses it.
     */
    @EnabledOnOs(OS.LINUX)
    @ParameterizedTest
    @CsvSource({
            "TERM=xterm, '', true",
            "TERM=xterm NO_COLOR=, '', true",
            "TERM=xterm, > output.txt, true",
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
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .redirectInput(new File("/dev/null"));
        builder.environment().put("SHELL", "/bin/sh");
        builder.environment().put("JAVA", LocalSystem.defaultJava());
        builder.environment().put("CLASSES", System.getProperty("java.class.path"));
        Process process = builder.start();
        String console;
        try (InputStream input = process.getInputStream()) {
            console = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            process.destroyForcibly().waitFor();
        }
        Path errors = directory.resolve("errors.txt");
        if (Files.exists(errors)) {
            console += Files.readString(errors);
        }

        assertTrue(console.contains(": before"), console);
        assertEquals(colors, console.contains("\u001b"), console);
        String colored = "\u001b\\[34m INFO\u001b\\[0;39m \\d+ --- \\[           main] "
                + "\u001b\\[36mi\\.g\\.j\\.s\\.f\\.LogSystemTest {17}\u001b\\[0;39m : Server 3f2a9c1e: after\\[31m";
        assertEquals(colors, Pattern.compile("(?m)^" + START + colored + "\r?$").matcher(console).find(), console);
        // The file has the same line without the colors.
        String log = Files.readString(directory.resolve("data/latest.log"));
        assertFalse(log.contains("\u001b"), log);
        assertEquals(
                log.lines().toList(),
                console.replaceAll("\u001b\\[[\\d;]*m", "").lines().filter(line -> line.contains(": after")).toList()
        );
    }

    /**
     * Logs like the application: first only to the console, and then also to the file.
     */
    static final class ConsoleProcess {

        public static void main(String[] arguments) {
            LogSystem.startConsole();
            LOG.info("before");
            LogSystem.start(Path.of(arguments[0]).toAbsolutePath(), Configuration.defaults().logging());
            try (var _ = LogScope.of(server())) {
                LOG.info("after\u001b[31m");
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
                "java.nio.file.FileSystemException: No space left on device",
                SafeThrowableConverter.describe(new FileSystemException(MARKER, null, "No space left on device"))
        );
        // The usual reason on Windows why a file cannot be changed.
        String used = "The process cannot access the file because it is being used by another process";
        assertEquals(
                "java.nio.file.FileSystemException: " + used,
                SafeThrowableConverter.describe(new FileSystemException(MARKER, MARKER, used))
        );
        assertEquals(
                "java.io.IOException: No space left on device",
                SafeThrowableConverter.describe(new IOException("No space left on device"))
        );
        assertEquals(
                "java.lang.OutOfMemoryError: Java heap space",
                SafeThrowableConverter.describe(new OutOfMemoryError("Java heap space"))
        );
        assertEquals("java.io.IOException", SafeThrowableConverter.describe(new IOException()));
        assertEquals("error.eula", SafeThrowableConverter.describe(new UserException("error.eula")));
    }

    /**
     * The type of an error does not tell who wrote its message.
     */
    @Test
    void leavesOutMessagesOfAllTypes() {
        for (Throwable error : List.of(
                new NullPointerException(MARKER),
                new IndexOutOfBoundsException(MARKER),
                new ClassCastException(MARKER),
                new MissingResourceException(MARKER, MARKER, MARKER),
                new NoClassDefFoundError(MARKER),
                new OutOfMemoryError(MARKER),
                new IllegalArgumentException(MARKER),
                new FileSystemException("a", "b", MARKER),
                new FileSystemException("HTTP 503"),
                new IOException("HTTP 5030"),
                new IOException("HTTP 503" + MARKER),
                new IOException("error=123456"),
                new IOException("Broken pipe " + MARKER),
                new IOException(MARKER + " HTTP 503")
        )) {
            assertEquals(error.getClass().getName() + " (message left out)", SafeThrowableConverter.describe(error));
        }
    }

    @Test
    void leavesOutUnknownTextKeys() throws IOException {
        start("");
        String type = UserException.class.getName();
        assertEquals(type, SafeThrowableConverter.describe(new UserException(MARKER)));
        assertEquals(type, SafeThrowableConverter.describe(new UserException(null)));
        LOG.warn("Failed", new UserException(MARKER));
        assertTrue(log().contains(": Failed: " + type + " (LogSystemTest.java:"), log());
        assertFalse(log().contains(MARKER), log());
    }

    @Test
    void leavesPrivateDataOutOfNestedErrors() throws IOException {
        start("");
        IOException error = new IOException("HTTP 503: " + MARKER, new NullPointerException(MARKER));
        error.addSuppressed(new IOException(
                "CreateProcess error=2, " + MARKER,
                new UncheckedIOException(MARKER, new NoSuchFileException(MARKER, MARKER, MARKER))
        ));
        error.addSuppressed(new UserException("error.java.missing", MARKER));
        error.getCause().addSuppressed(error);
        LOG.error("Failed", error);
        String log = log();
        assertFalse(log.contains(MARKER), log);
        assertTrue(log.contains("\njava.io.IOException: HTTP 503" + System.lineSeparator() + "\tat "), log);
        assertTrue(log.contains("\tSuppressed: java.io.IOException: CreateProcess error=2"), log);
        assertTrue(log.contains("\tCaused by: java.io.UncheckedIOException (message left out)"), log);
        assertTrue(log.contains("\tCaused by: java.nio.file.NoSuchFileException (message left out)"), log);
        assertTrue(log.contains("\tSuppressed: error.java.missing"), log);
        assertTrue(log.contains("\nCaused by: java.lang.NullPointerException (message left out)"), log);
        assertTrue(log.contains("CIRCULAR REFERENCE: java.io.IOException: HTTP 503"), log);
        assertTrue(log.contains("(LogSystemTest.java:"), log);
    }

    /**
     * The user needs the details to solve the problem, so only the log leaves them out.
     */
    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void windowKeepsDetails(String language) throws IOException {
        start("");
        Texts texts = new Texts(language);
        assertEquals(
                texts.get("error.java.missing", MARKER),
                texts.describe(new UserException("error.java.missing", MARKER))
        );
        assertEquals(
                texts.get("error.unexpected", "NullPointerException: " + MARKER),
                texts.describe(new NullPointerException(MARKER))
        );
        assertFalse(log().contains(MARKER), log());
    }

    /**
     * The user can edit both files by hand.
     */
    @Test
    void leavesOutTextFromEditedFiles() throws IOException {
        start("");
        ServerProfile profile = new ObjectMapper().readValue("{\"id\": \"" + MARKER + "\"}", ServerProfile.class);
        try (var _ = LogScope.of(profile)) {
            LOG.info("started");
        }
        Path settings = Files.writeString(directory.resolve("edited.properties"), MARKER + " password\n");
        Configuration.load(settings).problems().forEach(LOG::warn);
        assertFalse(log().contains(MARKER), log());
        assertTrue(Pattern.compile(": Server [0-9a-f]{8}: started").matcher(log()).find(), log());
        assertTrue(log().contains(": spawnhelm.properties: 1 unknown setting"), log());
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
                "background",
                () -> {
                    throw new StackOverflowError();
                }
        );
        String log = log();
        assertTrue(log.contains("[     background] "), log);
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
        Configuration.Loaded loaded = Configuration.load(
                Files.writeString(directory.resolve("test.properties"), settings)
        );
        assertEquals(List.of(), loaded.problems());
        file = new LogFile(data);
        LogSystem.start(data, loaded.configuration().logging(), 2000);
    }

    private static void logMessages(int from, int to) {
        IntStream.range(from, to).forEach(i -> LOG.info("message " + i));
    }

    /**
     * The numbers of the messages in the archives, from the oldest to the newest, and in the current file.
     */
    private static List<Integer> messages(Path data, String name) throws IOException {
        List<String> lines = new ArrayList<>();
        for (Path archive : archives(data)) {
            lines.addAll(unpack(archive));
        }
        lines.addAll(Files.readAllLines(data.resolve(name)));
        return numbersOf(lines);
    }

    private static List<Integer> numbersOf(List<String> lines) {
        return lines.stream()
                .map(line -> Integer.valueOf(line.replaceFirst(".*message ", "")))
                .toList();
    }

    private static List<String> unpack(Path archive) throws IOException {
        try (InputStream input = new GZIPInputStream(Files.newInputStream(archive))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static List<Path> archives(Path data) throws IOException {
        // The date comes first, because a test can run at midnight.
        return names(data).stream()
                .filter(name -> name.matches(ARCHIVE))
                .sorted(Comparator.comparing((String name) -> name.replaceFirst(ARCHIVE, "$1"))
                        .thenComparing(name -> Integer.valueOf(name.replaceFirst(ARCHIVE, "$2"))))
                .map(data::resolve)
                .toList();
    }

    private static Set<String> names(Path data) throws IOException {
        try (Stream<Path> list = Files.list(data)) {
            return list.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private static List<Integer> numbers(int from, int to) {
        return IntStream.range(from, to).boxed().toList();
    }

    private static String archive(int daysAgo, int number) {
        return full(daysAgo, number) + ".gz";
    }

    private static String full(int daysAgo, int number) {
        return "spawnhelm-" + LocalDate.now().minusDays(daysAgo) + "-" + number + ".log";
    }

    private void write(String name, String text) throws IOException {
        Files.writeString(directory.resolve(name), text);
    }

    @Test
    void compressesFullFiles() throws IOException {
        startSmall(directory, "");
        logMessages(0, 100);
        stop();
        assertEquals(numbers(0, 100), messages(directory, "latest.log"));
        assertTrue(Files.size(directory.resolve("latest.log")) < 2500);
        List<Path> archives = archives(directory);
        assertTrue(archives.size() > 2, archives::toString);
        for (Path archive : archives) {
            assertTrue(Files.size(archive) < 1000, archive::toString);
        }
        // Nothing else is left.
        assertEquals(archives.size() + 2, names(directory).size());
    }

    @Test
    void usesChosenSizeOfFile() throws IOException {
        start("logging.file-size-kb=64");
        String text = "x".repeat(1000);
        IntStream.range(0, 70).forEach(i -> LOG.info(text));
        stop();
        assertEquals(1, archives(directory).size());
    }

    @Test
    void continuesNumbersAfterRestart() throws IOException {
        for (int i = 0; i < 300; i += 100) {
            startSmall(directory, "");
            logMessages(i, i + 100);
            stop();
        }
        // More than nine, so the numbers cannot be compared as text.
        assertTrue(archives(directory).size() > 10, () -> assertDoesNotThrow(() -> names(directory)).toString());
        assertEquals(numbers(0, 300), messages(directory, "latest.log"));
    }

    /**
     * These characters have a special meaning in the names of files, or for Logback.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {"spawnhelm.log", "log", "100%i %d{yyyy} [a+b] (c)$&{d}^.log", "$1.log", "${user.name}.log",
                    "a}b{c.log", "my.log.gz", "00", "latest.log.1"}
    )
    void archivesFileWithOtherName(String name) throws IOException {
        archivesFile(Files.createDirectory(directory.resolve("data")), name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"100%", "100% ${new}", "${user.name}", "$$ $1", "%d{yyyy} %i", "a{b", "a}b", "[a+b] 'c'"})
    void archivesFileInOtherFolder(String name) throws IOException {
        archivesFile(directory.resolve(name), "latest.log");
    }

    private void archivesFile(Path data, String name) throws IOException {
        Files.writeString(Files.createDirectories(data).resolve(archive(40, 1)), "old");
        startSmall(data, "logging.file-name=" + name);
        logMessages(0, 100);
        stop();
        assertFalse(Files.exists(data.resolve(archive(40, 1))));
        int archives = archives(data).size();
        assertTrue(archives > 2, () -> "" + archives);
        assertEquals(numbers(0, 100), messages(data, name));
        assertEquals(archives + 1, names(data).size());
    }

    /**
     * Also those that are much older, for example after the user chose a lower number, and without a new archive.
     */
    @Test
    void deletesOldArchivesAtStart() throws IOException {
        for (int days : List.of(1, 9, 10, 11, 12, 40, 400)) {
            write(archive(days, 1), "old");
        }
        write(full(11, 2), "interrupted");
        startSmall(directory, "logging.history-days=10");
        stop();
        assertEquals(
                Set.of(archive(1, 1), archive(9, 1), archive(10, 1), "latest.log", "test.properties"),
                names(directory)
        );
    }

    @Test
    void limitsSizeOfAllArchives() throws IOException {
        for (String name : List.of(archive(1, 10), archive(1, 9), archive(2, 1), archive(3, 1))) {
            writeLarge(name, 4);
        }
        // Small enough, but older than an archive that has to go.
        write(archive(4, 1), "old");
        startSmall(directory, "logging.total-size-mb=10");
        stop();
        assertEquals(Set.of(archive(1, 10), archive(1, 9), "latest.log", "test.properties"), names(directory));
    }

    /**
     * Otherwise a low limit and a large file would delete the messages from just before a problem.
     */
    @Test
    void keepsNewestArchiveOfAnySize() throws IOException {
        writeLarge(archive(1, 2), 11);
        write(archive(1, 1), "old");
        startSmall(directory, "logging.total-size-mb=10");
        stop();
        assertEquals(Set.of(archive(1, 2), "latest.log", "test.properties"), names(directory));
    }

    private void writeLarge(String name, int megabytes) throws IOException {
        try (RandomAccessFile large = new RandomAccessFile(directory.resolve(name).toFile(), "rw")) {
            large.setLength(megabytes * 1024L * 1024);
        }
    }

    @Test
    void leavesOtherFilesAlone() throws IOException {
        String old = full(40, 1).replace(".log", "");
        Set<String> others = Set.of(
                "spawnhelm.0.log",
                "spawnhelm.1.log",
                "spawnkeeper.0.log",
                "spawnkeeper.1.log",
                "latest.log.1",
                "latest.log.9",
                "latest.log.1.gz",
                "x" + old + ".log.gz",
                old.replace("spawnhelm-", "") + ".log.gz",
                old.replace("spawnhelm", "other") + ".log.gz",
                "spawnhelm-1.log.gz",
                old.replaceFirst("-1$", "") + ".log.gz",
                old.replaceFirst("1$", "01") + ".log.gz",
                "spawnhelm-2020-02-30-1.log.gz",
                "spawnhelm-2020-02-20-9999999999.log.gz",
                old + " (2).log.gz",
                old + " - Copy.log.gz",
                old + ".log.gz.bak",
                old + ".log.txt",
                old + ".zip"
        );
        for (String other : others) {
            write(other, "user");
        }
        Path folder = Files.createDirectory(directory.resolve(archive(40, 2)));
        startSmall(directory, "logging.history-days=1");
        logMessages(0, 100);
        stop();
        for (String other : others) {
            assertEquals("user", Files.readString(directory.resolve(other)), other);
        }
        assertTrue(Files.isDirectory(folder));
        assertTrue(Files.exists(directory.resolve(archive(0, 1))));
    }

    /**
     * The user can extract an archive and remove private data from the text before attaching it to a report.
     */
    @Test
    void leavesExtractedArchiveAlone() throws IOException {
        write(archive(0, 1), "archive");
        write(full(0, 1), "extracted");
        startSmall(directory, "");
        logMessages(0, 25);
        stop();
        assertEquals("archive", Files.readString(directory.resolve(archive(0, 1))));
        assertEquals("extracted", Files.readString(directory.resolve(full(0, 1))));
        assertTrue(Files.exists(directory.resolve(archive(0, 2))));
    }

    /**
     * The process ended before the archive was complete.
     */
    @Test
    void finishesInterruptedCompression() throws IOException {
        write(full(0, 3), "message 0\n");
        write(archive(0, 3) + ".tmp", "damaged");
        startSmall(directory, "");
        logMessages(1, 100);
        stop();
        assertEquals(numbers(0, 100), messages(directory, "latest.log"));
        assertEquals(directory.resolve(archive(0, 3)), archives(directory).getFirst());
        assertFalse(Files.exists(directory.resolve(full(0, 3))));
        assertFalse(Files.exists(directory.resolve(archive(0, 3) + ".tmp")));
    }

    /**
     * For example because the disk is full.
     */
    @Test
    void failedCompressionKeepsFullFile() throws Exception {
        write(full(0, 1), "message 0\n");
        // Nothing can be written to a file with this name.
        Path blocked = Files.createDirectories(directory.resolve(archive(0, 1) + ".tmp/x"));
        startSmall(directory, "");
        // The file is closed before the background work, so a message that comes later would be lost.
        for (int i = 0; i < 100 && log().isEmpty(); i++) {
            Thread.sleep(50);
        }
        stop();
        assertEquals("message 0\n", Files.readString(directory.resolve(full(0, 1))));
        assertTrue(log().contains(" WARN ") && log().contains(": A full log file cannot be compressed"), log());
        assertFalse(log().contains(directory.getFileName().toString()), log());
        Files.delete(blocked);
        Files.delete(blocked.getParent());
        startSmall(directory, "");
        stop();
        assertEquals(List.of("message 0"), unpack(directory.resolve(archive(0, 1))));
    }

    /**
     * Nothing waits for the compression, and the servers are stopped while Java shuts down.
     */
    @ParameterizedTest
    @ValueSource(strings = {"halt", "exit"})
    void endOfProcessLosesNoMessages(String end) throws Exception {
        Path errors = directory.resolve("errors.txt");
        Path data = directory.resolve("data");
        Process process = new ProcessBuilder(
                LocalSystem.defaultJava(),
                "-Xmx128m",
                "-cp",
                System.getProperty("java.class.path"),
                EndingProcess.class.getName(),
                data.toString(),
                end
        ).redirectError(errors.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        } finally {
            process.destroyForcibly().waitFor();
        }
        assertEquals(3, process.exitValue(), Files.readString(errors));
        // The next start finishes what was interrupted.
        startSmall(data, "");
        stop();
        assertEquals(numbers(0, EndingProcess.MESSAGES), messages(data, "latest.log"));
        Set<String> others = new HashSet<>(names(data));
        others.remove("latest.log");
        for (Path archive : archives(data)) {
            String name = archive.getFileName().toString();
            others.remove(name);
            Path full = data.resolve(name.replace(".gz", ""));
            // The process can end after the archive is complete and before the full file is deleted. The file then
            // stays, because it looks like one that the user has extracted.
            if (others.remove(full.getFileName().toString())) {
                assertEquals(unpack(archive), Files.readAllLines(full));
            }
        }
        assertEquals(Set.of(), others);
    }

    /**
     * Fills many files and ends while they are still being compressed.
     */
    static final class EndingProcess {

        static final int MESSAGES = 1000;

        public static void main(String[] arguments) {
            LogSystem.start(Path.of(arguments[0]), Configuration.defaults().logging(), 5000);
            if (arguments[1].equals("halt")) {
                logMessages(0, MESSAGES);
                Runtime.getRuntime().halt(3);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> logMessages(MESSAGES / 2, MESSAGES)));
            logMessages(0, MESSAGES / 2);
            System.exit(3);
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
        String old = "2026-01-15 12:00:00 INFO Spawnhelm 1.0.0\n";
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
        assertEquals(0, Files.size(blocked));
    }

    /**
     * In another process, because Logback keeps the standard error stream that it finds first.
     */
    @ParameterizedTest
    @ValueSource(strings = {"folder", "file"})
    void consoleLeavesPrivateDataOut(String blocked) throws Exception {
        Path data = directory.resolve(MARKER);
        if (blocked.equals("folder")) {
            Files.createFile(data);
        } else {
            Files.createDirectories(data.resolve("latest.log"));
        }
        Path output = directory.resolve("output.txt");
        Process process = new ProcessBuilder(
                LocalSystem.defaultJava(),
                "-Xmx128m",
                "-cp",
                System.getProperty("java.class.path"),
                BlockedProcess.class.getName(),
                data.toString()
        ).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        } finally {
            process.destroyForcibly().waitFor();
        }
        String text = Files.readString(output);
        assertFalse(text.contains(MARKER), text);
        assertFalse(text.contains("\u001b"), text);
        // The reason stays without the path.
        assertTrue(
                Pattern.compile(
                        " WARN .*: The log file cannot be written\\R[\\w.]+Exception \\(message left out\\)\\R\\tat "
                ).matcher(text).find(),
                text
        );
        assertTrue(text.contains("java.io.IOException: HTTP 503"), text);
        assertTrue(text.contains("[          other] "), text);
        assertTrue(text.contains(": Uncaught exception"), text);
        assertEquals(1, process.exitValue(), text);
    }

    /**
     * Cannot open its log file, and ends with an uncaught exception.
     */
    static final class BlockedProcess {

        public static void main(String[] arguments) throws Exception {
            LogSystem.start(Path.of(arguments[0]), Configuration.defaults().logging());
            onThread(MARKER, () -> LOG.error("Failed", new IOException("HTTP 503: " + MARKER)));
            throw new IllegalStateException(MARKER);
        }
    }

    @Test
    void consoleLeavesFilesAlone() throws Exception {
        file = new LogFile(directory);
        LogSystem.startConsole();
        LOG.error("before");
        onThread(
                "worker",
                () -> {
                    throw new IllegalStateException();
                }
        );
        try (Stream<Path> list = Files.list(directory)) {
            assertEquals(List.of(), list.toList());
        }
        LogSystem.start(directory, Configuration.defaults().logging());
        LOG.info("reserved");
        LogSystem.startConsole();
        LOG.error("after");
        assertEquals(1, log().lines().count(), log());
        assertTrue(log().endsWith(": reserved" + System.lineSeparator()), log());
        // Windows can only delete the file after it is closed.
        Files.delete(directory.resolve("latest.log"));
    }
}
