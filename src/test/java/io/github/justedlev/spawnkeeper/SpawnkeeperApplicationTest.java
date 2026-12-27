package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.server.FakeServer;
import io.github.justedlev.spawnkeeper.server.LaunchCommand;
import io.github.justedlev.spawnkeeper.ui.Texts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Starts the application in a process of its own, because the lock belongs to a process and JavaFX starts only once.
 */
@Timeout(120)
class SpawnkeeperApplicationTest {

    private static final String LOG = "latest.log";

    @TempDir
    Path directory;

    private Process copy;

    @AfterEach
    void closeCopy() throws InterruptedException {
        if (copy != null) {
            copy.destroyForcibly().waitFor();
        }
    }

    @ParameterizedTest
    @CsvSource({"installed, en", "installed, ru", "portable, en"})
    void secondCopyChangesNothing(String version, String language) throws Exception {
        boolean portable = version.equals("portable");
        AppStorage storage = storage(portable);
        // Another process than the copy, so this is the first one.
        storage.lock();
        try {
            Path data = prepare(storage, language, "logging.file-size-kb=64\nlogging.history-days=1\nunknown=1\n");
            Files.writeString(data.resolve("servers.json"), "[]");
            Files.writeString(data.resolve("backups.json"), "{}");
            Path logs = storage.logDirectory();
            // Full, so the next line would start a new file, and the archives are old enough to be deleted.
            Files.writeString(logs.resolve(LOG), "x".repeat(70_000));
            Files.writeString(logs.resolve("spawnkeeper-" + LocalDate.now().minusDays(5) + "-0.log.gz"), "older");
            Files.writeString(logs.resolve("spawnkeeper-" + LocalDate.now().minusDays(9) + "-0.log.gz"), "oldest");
            Map<String, String> before = files(directory);

            start(portable);
            assertEquals(new Texts(language).get("error.already-open", data), shown());
            assertEquals(before, files(directory));
            finish();
            assertEquals(before, files(directory));
            // Without the file, the reason is still on the standard error stream.
            assertTrue(errors().contains("error.already-open"), errors());
        } finally {
            storage.unlock();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reservesDataUntilProcessEnds(boolean portable) throws Exception {
        AppStorage storage = storage(portable);
        Path data = prepare(storage, "en", "logging.level=secret\n");
        // The second start needs what the first one released.
        for (int count = 1; count <= 2; count++) {
            start(portable);
            assertEquals(ObservedCopy.WINDOW, shown());
            assertEquals("error.already-open", assertThrows(UserException.class, storage::lock).key());
            finish();

            List<String> lines = Files.readAllLines(storage.logDirectory().resolve(LOG));
            assertEquals(3 * count, lines.size(), lines::toString);
            List<String> last = lines.subList(3 * count - 3, 3 * count);
            assertTrue(last.get(0).contains("Spawnkeeper (development version) started, Java "), last.get(0));
            assertTrue(last.get(1).contains(" WARN ") && last.get(1).contains("logging.level must be"), last.get(1));
            assertTrue(last.get(2).endsWith(": Spawnkeeper closes"), last.get(2));
            assertFalse(last.toString().contains("secret"));
        }
        assertDoesNotReserve(storage);
    }

    @Test
    void failedStartReleasesData() throws Exception {
        AppStorage storage = storage(false);
        Path data = prepare(storage, "en", "");
        Files.writeString(data.resolve("servers.json"), "damaged");
        start(false);
        assertTrue(shown().startsWith(new Texts("en").get("error.startup", "")));
        // The message is still open.
        assertDoesNotReserve(storage);
        String log = Files.readString(storage.logDirectory().resolve(LOG));
        assertTrue(log.contains(": The application cannot start"), log);
        finish();
        assertEquals(log, Files.readString(storage.logDirectory().resolve(LOG)));
        assertEquals("damaged", Files.readString(data.resolve("servers.json")));

        Files.writeString(data.resolve("servers.json"), "[]");
        start(false);
        assertEquals(ObservedCopy.WINDOW, shown());
        finish();
    }

    /**
     * The configuration is read from the old folder too.
     */
    @Test
    void movesFilesOfOlderVersion() throws Exception {
        Path old = prepareOldFiles("console.lines=wrong\n");
        Files.writeString(old.resolve("servers.json"), "[]");
        Files.writeString(old.resolve("spawnkeeper.0.log"), "older line\n");
        start(false);
        assertEquals(ObservedCopy.WINDOW, shown());
        finish();
        assertFalse(Files.exists(old));
        Path data = directory.resolve("home/Spawnkeeper");
        assertEquals(
                Set.of(
                        "servers.json", "settings.json", "spawnkeeper.properties", "spawnkeeper.lock",
                        Path.of("logs", ".spawnkeeper-logs").toString(), Path.of("logs", LOG).toString()
                ), files(data).keySet()
        );
        String log = Files.readString(data.resolve("logs").resolve(LOG));
        assertTrue(log.contains("console.lines must be"), log);
    }

    @Test
    void differentListsStopTheStart() throws Exception {
        Path old = prepareOldFiles("");
        Files.writeString(old.resolve("servers.json"), "[]");
        Path data = Files.createDirectories(directory.resolve("home/Spawnkeeper"));
        Files.writeString(data.resolve("servers.json"), "[ ]");
        start(false);
        assertEquals(
                new Texts("ru").get("error.data.twice", old.resolve("servers.json"), data.resolve("servers.json")),
                shown()
        );
        // The message is still open, and the user can already repair the files and start again.
        assertDoesNotReserve(storage(false));
        finish();
        assertEquals("[]", Files.readString(old.resolve("servers.json")));
        assertEquals("[ ]", Files.readString(data.resolve("servers.json")));
        assertFalse(Files.exists(data.resolve("logs")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void startsWithoutFolderForLog(boolean portable) throws Exception {
        AppStorage storage = storage(portable);
        Path data = directory.resolve(portable ? "portable/data" : "home/Spawnkeeper");
        Files.createDirectories(data);
        // Files in place of the folders fail on every system, also for administrators.
        Files.writeString(data.resolve("logs"), "file");
        Files.writeString(data.resolve("spawnkeeper-logs"), "file");
        Files.writeString(data.resolve("settings.json"), "{\"language\": \"en\", \"checkReleases\": false}");
        start(portable);
        assertEquals(ObservedCopy.WINDOW, shown());
        finish();
        assertTrue(errors().contains("The log file cannot be written"), errors());
        assertEquals("file", Files.readString(data.resolve("logs")));
        assertEquals("file", Files.readString(data.resolve("spawnkeeper-logs")));
        assertDoesNotReserve(storage);
    }

    /**
     * The files that version 1.2.0 has with Russian as the language.
     */
    private Path prepareOldFiles(String configuration) throws IOException {
        Path old = Files.createDirectories(directory.resolve("home/.spawnkeeper"));
        Files.writeString(old.resolve("settings.json"), "{\"language\": \"ru\", \"checkReleases\": false}");
        Files.writeString(old.resolve("spawnkeeper.properties"), configuration);
        return old;
    }

    @Test
    void failureOfInterfaceReachesLogFile() throws Exception {
        AppStorage storage = storage(false);
        Path data = prepare(storage, "en", "");
        start(false, "-Dglass.platform=Missing");
        assertEquals(1, copy.waitFor(), errors());
        String log = Files.readString(storage.logDirectory().resolve(LOG));
        assertTrue(log.contains(": The application failed"), log);
        assertDoesNotReserve(storage);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stopsServerBeforeProcessEnds(boolean signal) throws Exception {
        AppStorage storage = storage(false);
        prepare(storage, "en", "");
        Path jar = FakeServer.createJar(Files.createDirectory(directory.resolve("server")));
        Eula.setAccepted(jar.getParent(), true);
        storage.saveServers(List.of(ServerProfile.create("First", jar)));
        start(false);
        assertEquals(ObservedCopy.WINDOW, shown());
        copy.getOutputStream().write((ObservedCopy.START + "\n").getBytes(StandardCharsets.UTF_8));
        copy.getOutputStream().flush();
        Path log = storage.logDirectory().resolve(LOG);
        while (!Files.readString(log).contains(": ready")) {
            assertTrue(copy.isAlive(), errors());
            Thread.sleep(50);
        }
        if (signal) {
            // Windows can only end a process by force, which runs no shutdown hook.
            assumeTrue(copy.supportsNormalTermination());
            copy.destroy();
            copy.waitFor();
        } else {
            // Without the question of the window, as if something else had ended JavaFX.
            finish();
        }
        List<String> lines = Files.readAllLines(log);
        // After a signal, JavaFX ends at the same time and can log errors of its own.
        List<String> steps = lines.stream()
                .filter(line -> line.contains(" i.g.j.s.ApplicationRuntime ") || line.contains(".ServerProcess "))
                .toList();
        List<String> last = steps.subList(steps.size() - 3, steps.size());
        assertTrue(last.get(0).endsWith(": Spawnkeeper closes"), lines::toString);
        assertTrue(last.get(1).endsWith(": stopping"), lines::toString);
        assertTrue(last.get(2).endsWith(": stopped, exit code 0"), lines::toString);
        assertDoesNotReserve(storage);
    }

    @Test
    void reportsPortableFolderWithoutAccess() throws Exception {
        // A file in place of the folder fails on every system, also for administrators.
        Files.writeString(directory.resolve("portable"), "file");
        start(true, "-Duser.language=en");
        assertEquals(
                new Texts("en").get("error.portable.read-only", directory.resolve("portable")), shown()
        );
        finish();
        assertEquals("file", Files.readString(directory.resolve("portable")));
    }

    private AppStorage storage(boolean portable) {
        return portable
                ? AppStorage.portable(directory.resolve("portable"))
                : AppStorage.inHome(directory.resolve("home"));
    }

    /**
     * Writes the settings of the user and returns the data folder.
     */
    private static Path prepare(AppStorage storage, String language, String configuration) throws IOException {
        Files.createDirectories(storage.logDirectory());
        Path data = Files.createDirectories(storage.configurationFile().getParent());
        // The tests must not use the internet, for example to look for new releases.
        Files.writeString(
                data.resolve("settings.json"), "{\"language\": \"" + language + "\", \"checkReleases\": false}"
        );
        Files.writeString(storage.configurationFile(), configuration);
        return data;
    }

    private void start(boolean portable, String... options) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                LaunchCommand.defaultJava(), "-Xmx256m", "-Dstdout.encoding=UTF-8", "-Dglass.platform=Headless",
                "-Dprism.order=sw", "-Djavafx.cachedir=" + System.getProperty("javafx.cachedir"),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                // Also for the portable version, so that a mistake cannot reach the real data.
                "-Duser.home=" + directory.resolve("home")
        ));
        if (portable) {
            command.add("-Dspawnkeeper.portable=" + directory.resolve("portable"));
        }
        command.addAll(List.of(options));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), ObservedCopy.class.getName()));
        copy = new ProcessBuilder(command).redirectError(errorFile()).start();
    }

    private String shown() throws IOException {
        String line = new BufferedReader(new InputStreamReader(copy.getInputStream(), StandardCharsets.UTF_8))
                .readLine();
        assertTrue(line != null, errors());
        return line;
    }

    /**
     * Closes what the copy shows and waits until its process ends by itself.
     */
    private void finish() throws Exception {
        copy.getOutputStream().write('\n');
        copy.getOutputStream().flush();
        assertEquals(0, copy.waitFor(), errors());
    }

    private File errorFile() {
        return directory.resolve("errors.txt").toFile();
    }

    private String errors() throws IOException {
        return Files.readString(errorFile().toPath());
    }

    private static void assertDoesNotReserve(AppStorage storage) throws UserException {
        storage.lock();
        storage.unlock();
    }

    /**
     * The content of all files except the lock, which Windows does not let anyone read while it is held.
     */
    private static Map<String, String> files(Path folder) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> list = Files.walk(folder)) {
            for (Path file : list.filter(Files::isRegularFile).filter(file -> !file.endsWith("errors.txt")).toList()) {
                files.put(
                        folder.relativize(file).toString(),
                        file.endsWith("spawnkeeper.lock") ? "" : Files.readString(file)
                );
            }
        }
        return files;
    }
}
