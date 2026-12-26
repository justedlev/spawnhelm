package io.github.justedlev.spawnkeeper.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.server.LaunchCommand;
import io.github.justedlev.spawnkeeper.ui.Texts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogSystemTest {

    /**
     * The time at the start of each line.
     */
    private static final String START = "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}(?:Z|[+-]\\d\\d:\\d\\d) ";
    private static final String ARCHIVE = "spawnkeeper-(\\d{4}-\\d\\d-\\d\\d)-(\\d{1,9})\\.log\\.gz";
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
                SafeThrowableConverter.describe(new FileSystemException("/home/player", null, "The disk is full"))
        );
        assertEquals(
                "java.io.IOException: No space left on device",
                SafeThrowableConverter.describe(new IOException("No space left on device"))
        );
        assertEquals(
                "java.lang.NullPointerException: name",
                SafeThrowableConverter.describe(new NullPointerException("name"))
        );
        assertEquals("java.io.IOException", SafeThrowableConverter.describe(new IOException()));
        assertEquals("error.eula", SafeThrowableConverter.describe(new UserException("error.eula")));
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
        assertTrue(log.contains("[         worker] "), log);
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
        LogSystem.start(data, loaded.configuration(), 2000);
    }

    private static void logMessages(int from, int to) {
        for (int i = from; i < to; i++) {
            LOG.info("message " + i);
        }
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

    private static byte[] compressed(String text) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        try (OutputStream output = new GZIPOutputStream(content)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return content.toByteArray();
    }

    @Test
    void compressesFullFiles() throws IOException {
        startSmall(directory, "logging.files=100");
        logMessages(0, 100);
        // Waits for the compression, which runs in the background.
        stop();
        assertEquals(numbers(0, 100), messages(directory, "latest.log"));
        assertTrue(Files.size(directory.resolve("latest.log")) < 4000);
        List<Path> archives = archives(directory);
        assertTrue(archives.size() > 2, archives::toString);
        // Nothing else is left.
        assertEquals(archives.size() + 2, names(directory).size());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void keepsChosenNumberOfArchives(int count) throws IOException {
        startSmall(directory, "logging.files=" + count);
        logMessages(0, 100);
        stop();
        assertEquals(count, archives(directory).size());
        // Without a gap up to the newest message.
        List<Integer> messages = messages(directory, "latest.log");
        assertEquals(numbers(messages.getFirst(), 100), messages);
        assertEquals(count + 2, names(directory).size());
    }

    /**
     * These characters have a special meaning in the names of files, or for Log4j.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {"spawnkeeper.log", "log", "100%i %d{yyyy} [a+b] (c)$&{d}^.log", "$1.log", "my.log.gz", "00",
                    "latest.log.1"}
    )
    void archivesFileWithOtherName(String name) throws IOException {
        Path data = Files.createDirectories(directory.resolve("100% ${new}"));
        startSmall(data, "logging.files=2\nlogging.file-name=" + name);
        logMessages(0, 100);
        stop();
        assertEquals(2, archives(data).size());
        List<Integer> messages = messages(data, name);
        assertEquals(numbers(messages.getFirst(), 100), messages);
    }

    @Test
    void lowerNumberDeletesOldestArchives() throws IOException {
        for (int i = 1; i <= 5; i++) {
            Path archive = Files.write(directory.resolve("spawnkeeper-2026-01-15-" + i + ".log.gz"), compressed("old"));
            Files.setLastModifiedTime(archive, FileTime.from(Instant.parse("2026-01-15T12:00:00Z").plusSeconds(i)));
        }
        // Left by a compression that was interrupted.
        write("spawnkeeper-2026-01-14-1.log.gz.tmp", "damaged");
        Files.setLastModifiedTime(
                directory.resolve("spawnkeeper-2026-01-14-1.log.gz.tmp"),
                FileTime.from(Instant.parse("2026-01-14T12:00:00Z"))
        );
        startSmall(directory, "logging.files=2");
        // Enough for one full file.
        logMessages(0, 25);
        stop();
        Set<String> names = names(directory);
        assertEquals(4, names.size(), names::toString);
        assertTrue(names.contains("spawnkeeper-2026-01-15-5.log.gz"), names::toString);
    }

    @Test
    void leavesOtherFilesAlone() throws IOException {
        Set<String> others = Set.of(
                "spawnkeeper.0.log", "spawnkeeper.1.log", "latest.log.1", "latest.log.9", "latest.log.1.gz",
                "2026-01-15-1.log.gz", "other-2026-01-15-1.log.gz", "xspawnkeeper-2026-01-15-1.log.gz",
                "spawnkeeper-1.log.gz", "spawnkeeper-2026-01-15.log.gz", "spawnkeeper-2026-01-15-1 (2).log.gz",
                "spawnkeeper-2026-01-15-1 - Copy.log.gz", "spawnkeeper-2026-01-15-1.log.gz.bak",
                "spawnkeeper-2026-01-15-1.log",
                "spawnkeeper-2026-01-15-1.log.txt", "spawnkeeper-2026-01-15-1.zip"
        );
        for (String other : others) {
            Files.writeString(directory.resolve(other), "user");
        }
        startSmall(directory, "logging.files=1");
        logMessages(0, 100);
        stop();
        for (String other : others) {
            assertEquals("user", Files.readString(directory.resolve(other)), other);
        }
        assertEquals(others.size() + 3, names(directory).size());
    }

    /**
     * The process ended during the compression, so the full file is still there, next to a part of its archive.
     */
    @Test
    void keepsLogOfInterruptedCompression() throws IOException {
        String interrupted = "spawnkeeper-" + LocalDate.now() + "-1.log";
        write(interrupted, "older messages");
        write(interrupted + ".gz.tmp", "damaged");
        startSmall(directory, "logging.files=1");
        logMessages(0, 100);
        stop();
        assertEquals("older messages", Files.readString(directory.resolve(interrupted)));
        // Deleted like an old archive.
        assertFalse(Files.exists(directory.resolve(interrupted + ".gz.tmp")));
        assertEquals(1, archives(directory).size());
        List<Integer> messages = messages(directory, "latest.log");
        assertEquals(numbers(messages.getFirst(), 100), messages);
    }

    private void write(String name, String text) throws IOException {
        Files.writeString(directory.resolve(name), text);
    }

    /**
     * Without the shutdown hook of Log4j, nothing waits for the compression.
     */
    @ParameterizedTest
    @ValueSource(strings = {"halt", "exit"})
    void endOfProcessLosesNoMessages(String end) throws Exception {
        Path errors = directory.resolve("errors.txt");
        Path data = directory.resolve("data");
        Path settings = Files.writeString(directory.resolve("settings.properties"), "logging.files=100");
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
        // Each full file is either an archive or, if its compression was interrupted, still there.
        List<String> lines = new ArrayList<>(Files.readAllLines(data.resolve("latest.log")));
        for (String name : names(data)) {
            Path path = data.resolve(name);
            if (name.endsWith(".log.gz")) {
                lines.addAll(read(path));
            } else if (name.endsWith(".log") && !name.equals("latest.log")
                    && !Files.exists(data.resolve(name + ".gz"))) {
                lines.addAll(Files.readAllLines(path));
            }
        }
        assertEquals(numbers(0, EndingProcess.MESSAGES), numbersOf(lines).stream().sorted().toList());
    }

    /**
     * Writes messages and ends while the last full file is usually still being compressed.
     */
    static final class EndingProcess {

        static final int MESSAGES = 5000;

        public static void main(String[] arguments) {
            LogSystem.start(
                    Path.of(arguments[0]), Configuration.load(Path.of(arguments[1])).configuration(), 20_000
            );
            if (arguments[2].equals("halt")) {
                logMessages(0, MESSAGES);
                Runtime.getRuntime().halt(3);
            }
            // As when the servers are stopped, which fills more files while Java shuts down.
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
        assertDoesNotThrow(() -> LogSystem.start(blocked, Configuration.defaults()));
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

    @Test
    void portableVersionLogsToItsFolder() {
        assertEquals(directory.resolve(".spawnkeeper"), AppStorage.inHome(directory).logDirectory());
        assertEquals(directory.toAbsolutePath().resolve("data"), AppStorage.portable(directory).logDirectory());
    }
}
