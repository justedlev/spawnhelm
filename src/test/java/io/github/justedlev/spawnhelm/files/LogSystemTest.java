package io.github.justedlev.spawnhelm.files;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.ui.Texts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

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

    @Test
    void limitsSize() throws IOException {
        int limit = 20_000;
        file = new LogFile(directory);
        LogSystem.start(directory, Configuration.defaults(), limit);
        for (int i = 0; i < 1000; i++) {
            LOG.info("message " + i);
        }
        assertTrue(log().contains("message 999"));
        List<Path> files;
        try (Stream<Path> list = Files.list(directory)) {
            files = list.filter(path -> path.getFileName().toString().startsWith("latest.log")).toList();
        }
        assertEquals(2, files.size());
        for (Path path : files) {
            // A file is replaced after the message that exceeds the limit.
            assertTrue(Files.size(path) < 2 * limit, path + ": " + Files.size(path));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4})
    void keepsChosenNumberOfFiles(int count) throws IOException {
        assertKeepsFiles("latest.log", "logging.files=" + count, count);
    }

    /**
     * These characters have a special meaning in regular expressions, or in the file names of Log4j.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {"spawnhelm.log", "log", "100%i %d{yyyy} [a+b] (c)$&{d}^.log", "$1.log", "my.log.gz", "00"}
    )
    void keepsChosenNumberOfFilesWithOtherName(String name) throws IOException {
        assertKeepsFiles(name, "logging.files=3\nlogging.file-name=" + name, 3);
    }

    private void assertKeepsFiles(String name, String settings, int count) throws IOException {
        // Both signs have a special meaning in the file names of Log4j.
        Path data = Files.createDirectories(directory.resolve("100% ${new}"));
        Path file = Files.writeString(directory.resolve("test.properties"), settings);
        Configuration.Loaded loaded = Configuration.load(file);
        assertEquals(List.of(), loaded.problems());
        // Files of the user and of older versions, with names that are close to those of the log files.
        Set<String> others = Set.of(
                "spawnhelm.0.log", "spawnhelm.1.log", "spawnhelm.9.log", "spawnkeeper.0.log", "spawnkeeper.1.log",
                "latest-log.9", "latest.9.log",
                "other.log.9", "x" + name + ".9", name + ".9.txt", name + ".9x", name + "-9", name + ".old"
        );
        for (String other : others) {
            Files.writeString(data.resolve(other), "user");
        }
        // Left from a higher number of files.
        Files.writeString(data.resolve(name + ".9"), "old");
        Files.writeString(data.resolve(name + ".19"), "old");
        this.file = new LogFile(data);
        LogSystem.start(data, loaded.configuration(), 2000);
        for (int i = 0; i < 200; i++) {
            LOG.info("message " + i);
        }
        // Waits until Log4j has deleted the old files, which it does in the background.
        stop();
        for (String other : others) {
            assertEquals("user", Files.readString(data.resolve(other)), other);
        }
        try (Stream<Path> list = Files.list(data)) {
            assertEquals(
                    Stream.concat(Stream.of(name), IntStream.range(1, count).mapToObj(i -> name + "." + i)).toList(),
                    list.map(path -> path.getFileName().toString())
                            .filter(found -> !others.contains(found))
                            .sorted()
                            .toList()
            );
        }
        String current = Files.readString(data.resolve(name));
        assertTrue(current.endsWith(": message 199" + System.lineSeparator()), current);
        assertTrue(Files.size(data.resolve(name)) < 4000);
        if (count > 1) {
            // The file with the number 1 is the newest of the older ones.
            String first = current.lines().findFirst().orElseThrow().replaceFirst(".*: message ", "");
            String older = Files.readString(data.resolve(name + ".1"));
            assertTrue(older.endsWith(": message " + (Integer.parseInt(first) - 1) + System.lineSeparator()), older);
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
        assertDoesNotThrow(() -> LogSystem.start(blocked, Configuration.defaults()));
        assertDoesNotThrow(() -> LOG.error("Unexpected error", new IOException("test")));
        assertDoesNotThrow(() -> LOG.info("test"));
    }

    @Test
    void consoleLeavesFilesAlone() throws Exception {
        file = new LogFile(directory);
        LogSystem.startConsole();
        LOG.error("before");
        onThread(
                "worker", () -> {
                    throw new IllegalStateException();
                }
        );
        try (Stream<Path> list = Files.list(directory)) {
            assertEquals(List.of(), list.toList());
        }
        LogSystem.start(directory, Configuration.defaults());
        LOG.info("reserved");
        LogSystem.startConsole();
        LOG.error("after");
        assertEquals(1, log().lines().count(), log());
        assertTrue(log().endsWith(": reserved" + System.lineSeparator()), log());
        // Windows can only delete the file after it is closed.
        Files.delete(directory.resolve("latest.log"));
    }

    @Test
    void portableVersionLogsToItsFolder() {
        assertEquals(directory.resolve(".spawnhelm"), AppStorage.inHome(directory).logDirectory());
        assertEquals(directory.toAbsolutePath().resolve("data"), AppStorage.portable(directory).logDirectory());
    }
}
