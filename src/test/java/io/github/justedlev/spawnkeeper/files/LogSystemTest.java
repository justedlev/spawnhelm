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
    private static final String ARCHIVE = "spawnkeeper-\\d{4}-\\d\\d-\\d\\d-(\\d{1,9})\\.log\\.gz";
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
     * The numbers of the messages in the archives, from the oldest archive to the newest, and in the current file.
     */
    private static List<Integer> messages(Path data, String name) throws IOException {
        List<String> lines = new ArrayList<>();
        for (Path archive : archives(data)) {
            try (InputStream input = new GZIPInputStream(Files.newInputStream(archive))) {
                List<String> archived = new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
                assertTrue(archived.size() > 1, archived::toString);
                lines.addAll(archived);
            }
        }
        lines.addAll(Files.readAllLines(data.resolve(name)));
        return lines.stream()
                .map(line -> Integer.valueOf(line.replaceFirst(".*: message ", "")))
                .toList();
    }

    private static List<Path> archives(Path data) throws IOException {
        try (Stream<Path> list = Files.list(data)) {
            return list.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().matches(ARCHIVE))
                    .sorted(Comparator.comparingInt(LogSystemTest::number))
                    .toList();
        }
    }

    private static int number(Path archive) {
        return Integer.parseInt(archive.getFileName().toString().replaceFirst(ARCHIVE, "$1"));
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
        logMessages(0, 200);
        // Waits for the compression, which runs in the background.
        stop();
        assertEquals(numbers(0, 200), messages(directory, "latest.log"));
        assertTrue(Files.size(directory.resolve("latest.log")) < 4000);
        List<Path> archives = archives(directory);
        assertEquals(numbers(1, archives.size() + 1), archives.stream().map(LogSystemTest::number).toList());
        // Nothing else is left.
        assertEquals(archives.size() + 2, names(directory).size());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 3})
    void keepsChosenNumberOfArchives(int count) throws IOException {
        startSmall(directory, "logging.files=" + count);
        logMessages(0, 200);
        stop();
        assertEquals(count, archives(directory).size());
        // Without a gap up to the newest message.
        List<Integer> messages = messages(directory, "latest.log");
        assertEquals(numbers(messages.getFirst(), 200), messages);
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
        logMessages(0, 200);
        stop();
        assertEquals(2, archives(data).size());
        List<Integer> messages = messages(data, name);
        assertEquals(numbers(messages.getFirst(), 200), messages);
    }

    @Test
    void lowerNumberDeletesOldestArchivesAtStart() throws IOException {
        // The numbers show the order, also if the clock was wrong.
        for (String archive : List.of("2026-01-15-9", "2099-01-01-10", "2026-01-15-11", "2026-01-16-12")) {
            Files.write(directory.resolve("spawnkeeper-" + archive + ".log.gz"), compressed("old"));
        }
        startSmall(directory, "logging.files=2");
        stop();
        assertEquals(List.of(11, 12), archives(directory).stream().map(LogSystemTest::number).toList());
    }

    @Test
    void leavesOtherFilesAlone() throws IOException {
        Set<String> others = Set.of(
                "spawnkeeper.0.log", "spawnkeeper.1.log", "latest.log.1", "latest.log.9", "latest.log.1.gz",
                "2026-01-15-1.log.gz", "other-2026-01-15-1.log.gz", "xspawnkeeper-2026-01-15-1.log.gz",
                "spawnkeeper-1.log.gz", "spawnkeeper-2026-01-15.log.gz", "spawnkeeper-2026-01-15-0.log.gz",
                "spawnkeeper-2026-01-15-01.log.gz", "spawnkeeper-2026-01-15-1 (2).log.gz",
                "spawnkeeper-2026-01-15-1 - Copy.log.gz", "spawnkeeper-2026-01-15-1.log.gz.bak",
                "spawnkeeper-2026-01-15-1.log.gz.tmp", "spawnkeeper-2026-01-15-1.log",
                "spawnkeeper-2026-01-15-1.log.txt", "spawnkeeper-2026-01-15-1.zip",
                "spawnkeeper-2026-01-15-99999999999999999999.log.gz", ".spawnkeeper-2026-01-15-1.log.gz.tmp"
        );
        for (String other : others) {
            Files.writeString(directory.resolve(other), "user");
        }
        // Extracting an archive can create a folder with the same name.
        Path folder = Files.createDirectory(directory.resolve("spawnkeeper-2026-01-15-2.log.gz"));
        Files.writeString(folder.resolve("log.txt"), "user");
        startSmall(directory, "logging.files=0");
        logMessages(0, 100);
        stop();
        startSmall(directory, "logging.files=1");
        logMessages(100, 200);
        stop();
        for (String other : others) {
            assertEquals("user", Files.readString(directory.resolve(other)), other);
        }
        assertEquals("user", Files.readString(folder.resolve("log.txt")));
        assertEquals(others.size() + 4, names(directory).size());
    }

    @Test
    void finishesInterruptedCompression() throws IOException {
        String unfinished = ".spawnkeeper-2026-01-15-%d.log.gz.123e4567-e89b-12d3-a456-426614174000.tmp";
        // Ended before the compression, during it, and before the uncompressed file was deleted.
        write("spawnkeeper-2026-01-15-1.log.uncompressed", "message 1\nmessage 2\n");
        write("spawnkeeper-2026-01-15-2.log.uncompressed", "message 3\nmessage 4\n");
        write(unfinished.formatted(2), "damaged");
        write("spawnkeeper-2026-01-15-3.log.uncompressed", "message 5\nmessage 6\n");
        Files.write(directory.resolve("spawnkeeper-2026-01-15-3.log.gz"), compressed("message 5\nmessage 6\n"));
        write("latest.log", ": message 7\n");
        startSmall(directory, "logging.files=3");
        LOG.info("message 8");
        stop();
        assertEquals(3, archives(directory).size());
        assertEquals(
                Set.of(
                        "test.properties", "latest.log", "spawnkeeper-2026-01-15-1.log.gz",
                        "spawnkeeper-2026-01-15-2.log.gz", "spawnkeeper-2026-01-15-3.log.gz"
                ), names(directory)
        );
        try (InputStream input = new GZIPInputStream(
                Files.newInputStream(directory.resolve("spawnkeeper-2026-01-15-2.log.gz"))
        )) {
            assertEquals("message 3\nmessage 4\n", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private void write(String name, String text) throws IOException {
        Files.writeString(directory.resolve(name), text);
    }

    /**
     * A folder in the place of the archive fails on every system, as a full disk would.
     */
    @Test
    void keepsLogThatCannotBeCompressed() throws IOException {
        String first = "spawnkeeper-2026-01-15-1.log";
        write(first + ".uncompressed", "first");
        write("spawnkeeper-2026-01-15-2.log.uncompressed", "second");
        Path blocked = Files.createDirectories(directory.resolve(first + ".gz/user")).getParent();
        startSmall(directory, "logging.files=5");
        String log = log();
        assertTrue(log.contains(" WARN ") && log.contains(": Older log files cannot be compressed or deleted"), log);
        assertFalse(log.contains(directory.toString()), log);
        stop();
        assertEquals("first", Files.readString(directory.resolve(first + ".uncompressed")));
        // The failure does not stop the others, and leaves no temporary file.
        assertEquals(
                Set.of(
                        "test.properties", "latest.log", first + ".uncompressed", first + ".gz",
                        "spawnkeeper-2026-01-15-2.log.gz"
                ), names(directory)
        );
        Files.delete(blocked.resolve("user"));
        Files.delete(blocked);
        startSmall(directory, "logging.files=5");
        stop();
        assertTrue(Files.isRegularFile(blocked));
        assertFalse(Files.exists(directory.resolve(first + ".uncompressed")));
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
        startSmall(data, "logging.files=100");
        stop();
        assertEquals(numbers(0, EndingProcess.MESSAGES), messages(data, "latest.log"));
        assertEquals(archives(data).size() + 1, names(data).size());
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
