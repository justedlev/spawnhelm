package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.DataFolder;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.files.LogFile;
import io.github.justedlev.spawnhelm.files.UnlockableDrive;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.LaunchCommand;
import io.github.justedlev.spawnhelm.ui.Texts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Most tests start the application in a process of its own, because a lock belongs to a process, and JavaFX starts only
 * once in each.
 */
@Timeout(120)
class SpawnhelmApplicationTest {

    private static final String LOG = "latest.log";

    @TempDir
    Path home;

    private Process copy;

    @AfterEach
    void killCopy() throws InterruptedException {
        if (copy != null) {
            copy.destroyForcibly().waitFor();
        }
    }

    @ParameterizedTest
    @CsvSource({"false, en", "false, ru", "true, en"})
    void secondCopyChangesNothing(boolean portable, String language) throws Exception {
        AppStorage storage = storage(portable);
        // This process is the first copy.
        storage.lock();
        try {
            Path data = prepare(storage, language, "logging.file-size-kb=64\nlogging.files=2\nunknown=1\n");
            Files.move(storage.configurationFile(), data.resolve("spawnkeeper.properties"));
            Files.writeString(data.resolve("servers.json"), "[]");
            Files.writeString(data.resolve("backups.json"), "{}");
            // Full, so the next line would start a new file and delete the oldest one.
            Path logs = storage.prepareLogDirectory();
            Files.writeString(logs.resolve(LOG), "x".repeat(70_000));
            Files.writeString(logs.resolve("latest.log.1"), "older");
            Files.writeString(logs.resolve("latest.log.2"), "oldest");
            Map<String, String> before = files(data);
            Map<String, String> logsBefore = files(logs);
            assertEquals(70_000, logsBefore.get(LOG).length());

            start(portable);
            assertEquals(new Texts(language).get("error.already-open", data), shown());
            finish();
            assertEquals(before, files(data));
            assertEquals(logsBefore, files(logs));
            // The only place for the reason.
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
        // The second start needs what the first one has released.
        for (int count = 1; count <= 2; count++) {
            start(portable);
            assertEquals(ObservedCopy.WINDOW, shown());
            assertEquals("error.already-open", assertThrows(UserException.class, storage::lock).key());
            finish();

            List<String> lines = Files.readAllLines(logs(portable).resolve(LOG));
            assertEquals(3 * count, lines.size(), lines::toString);
            List<String> last = lines.subList(3 * count - 3, 3 * count);
            assertTrue(
                    last.get(0).contains(": Spawnhelm (development version) started, Java "
                            + System.getProperty("java.version")),
                    last.get(0)
            );
            assertTrue(last.get(1).contains(" WARN ") && last.get(1).contains("logging.level must be"), last.get(1));
            assertTrue(last.get(2).endsWith(": Spawnhelm closes"), last.get(2));
            assertFalse(last.toString().contains("secret"));
        }
        assertFree(storage);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stopsServerBeforeProcessEnds(boolean signal) throws Exception {
        AppStorage storage = storage(false);
        prepare(storage, "en", "");
        Path jar = FakeServer.createJar(Files.createDirectory(home.resolve("server")));
        Eula.setAccepted(jar.getParent(), true);
        storage.saveServers(List.of(ServerProfile.create("First", jar)));
        start(false);
        assertEquals(ObservedCopy.WINDOW, shown());
        copy.getOutputStream().write((ObservedCopy.START + "\n").getBytes(StandardCharsets.UTF_8));
        copy.getOutputStream().flush();
        Path log = logs(false).resolve(LOG);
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
        // After a signal, JavaFX also ends itself. An event of the window can then fail, which is logged in between.
        List<String> lines = Files.readAllLines(log).stream()
                .filter(line -> line.contains(".ServerRuntime ") || line.contains(".ServerProcess "))
                .toList();
        List<String> last = lines.subList(lines.size() - 3, lines.size());
        assertTrue(last.get(0).endsWith(": Spawnhelm closes"), lines::toString);
        assertTrue(last.get(1).endsWith(": stopping"), lines::toString);
        assertTrue(last.get(2).endsWith(": stopped, exit code 0"), lines::toString);
        assertFree(storage);
    }

    @Test
    void failedStartReleasesData() throws Exception {
        AppStorage storage = storage(false);
        Path data = prepare(storage, "en", "");
        Files.writeString(data.resolve("servers.json"), "damaged");
        start(false);
        assertTrue(shown().startsWith(new Texts("en").get("error.startup", "")));
        // The message is still open.
        assertFree(storage);
        String log = Files.readString(logs(false).resolve(LOG));
        assertTrue(log.contains(": The application cannot start"), log);
        finish();
        // The copy did not own the file anymore.
        assertEquals(log, Files.readString(logs(false).resolve(LOG)));
        assertEquals("damaged", Files.readString(data.resolve("servers.json")));

        Files.writeString(data.resolve("servers.json"), "[]");
        start(false);
        assertEquals(ObservedCopy.WINDOW, shown());
        finish();
    }

    @Test
    void logsFailureOfJavaFx() throws Exception {
        AppStorage storage = storage(false);
        Path data = prepare(storage, "en", "");
        start(false, "-Dglass.platform=Missing");
        assertEquals(1, copy.waitFor(), errors());
        String log = Files.readString(logs(false).resolve(LOG));
        assertTrue(log.contains(": Uncaught exception"), log);
        assertFree(storage);
    }

    @Test
    void reportsPortableFolderWithoutAccess() throws Exception {
        // A file in place of the folder fails on every system, also for administrators.
        Path portable = Files.writeString(home.resolve("portable"), "file");
        start(true);
        assertEquals(new Texts("en").get("error.portable.read-only", portable), shown());
        finish();
        assertEquals("file", Files.readString(portable));
    }

    private AppStorage storage(boolean portable) {
        return portable ? AppStorage.portable(home.resolve("portable")) : AppStorage.inHome(home);
    }

    private Path logs(boolean portable) {
        if (portable) {
            return home.resolve("portable/data/logs");
        }
        return home.resolve(OS.WINDOWS.isCurrentOs() ? "AppData/Local/Spawnhelm/logs" : ".local/state/spawnhelm/logs");
    }

    /**
     * Writes the settings of the user and returns the data folder.
     */
    private static Path prepare(AppStorage storage, String language, String configuration) throws IOException {
        Path data = Files.createDirectories(storage.configurationFile().getParent());
        // The tests must not use the internet, for example to look for new releases.
        Files.writeString(
                data.resolve("settings.json"),
                "{\"language\": \"" + language + "\", \"checkReleases\": false}"
        );
        Files.writeString(storage.configurationFile(), configuration);
        return data;
    }

    private void start(boolean portable, String... options) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                LaunchCommand.defaultJava(),
                "-Xmx256m",
                "-Dstdout.encoding=UTF-8",
                "-Duser.language=en",
                "-Dglass.platform=Headless",
                "-Dprism.order=sw",
                "-Djavafx.cachedir=" + System.getProperty("javafx.cachedir"),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                // Also for the portable version, so that a mistake cannot reach the real data.
                "-Duser.home=" + home
        ));
        if (portable) {
            command.add("-Dspawnhelm.portable=" + home.resolve("portable"));
        }
        command.addAll(List.of(options));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), ObservedCopy.class.getName()));
        copy = new ProcessBuilder(command).redirectError(home.resolve("errors.txt").toFile()).start();
    }

    private String shown() throws IOException {
        String line = new BufferedReader(new InputStreamReader(copy.getInputStream(), StandardCharsets.UTF_8))
                .readLine();
        assertNotNull(line, errors());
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

    private String errors() throws IOException {
        return Files.readString(home.resolve("errors.txt"));
    }

    private static void assertFree(AppStorage storage) throws UserException {
        storage.lock();
        storage.unlock();
    }

    /**
     * The content of all files except the lock, which Windows does not let anyone read while it is held.
     */
    private static Map<String, String> files(Path data) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> list = Files.walk(data)) {
            for (Path file : list.filter(Files::isRegularFile).toList()) {
                String name = data.relativize(file).toString();
                files.put(name, name.equals("spawnhelm.lock") ? "" : Files.readString(file));
            }
        }
        return files;
    }

    @Test
    void movesDataBeforeTheLogStarts() throws Exception {
        writeOldList();
        AppStorage storage = AppStorage.inHome(home);
        try (LogFile log = new LogFile(logs(false))) {
            assertEquals(Optional.empty(), tryStart(storage));
            assertEquals("[]", Files.readString(DataFolder.of(home).resolve("servers.json")));
            assertTrue(log.read().contains(" started, Java "), log.read());
        }
    }

    @Test
    void conflictStopsStartUntilUserSolvesIt() throws Exception {
        writeOldList();
        Path current = Files.createDirectories(DataFolder.of(home)).resolve("servers.json");
        Files.writeString(current, "[ ]");
        AppStorage storage = AppStorage.inHome(home);
        try (LogFile ignored = new LogFile(logs(false))) {
            Path old = Files.move(home.resolve(".spawnkeeper"), home.resolve(".spawnhelm")).resolve("servers.json");
            assertEquals(Optional.of("error.data.twice"), tryStart(storage));
            assertEquals("[]", Files.readString(old));
            assertEquals("[ ]", Files.readString(current));
            assertFalse(Files.exists(logs(false)));
            Files.delete(current);
            assertEquals(Optional.empty(), tryStart(storage));
            assertEquals("[]", Files.readString(current));
        }
    }

    @Test
    void logsSettingsThatAreNotUsed() throws Exception {
        Files.createDirectories(DataFolder.of(home));
        Files.writeString(DataFolder.of(home).resolve("settings.json"), "{}");
        Files.createDirectory(home.resolve(".spawnhelm"));
        Files.writeString(home.resolve(".spawnhelm/settings.json"), "{ }");
        AppStorage storage = AppStorage.inHome(home);
        try (LogFile log = new LogFile(logs(false))) {
            assertEquals(Optional.empty(), tryStart(storage));
            assertTrue(log.read().contains(": An older version has a different settings.json"), log.read());
        }
    }

    @Test
    void startsWithoutLogFolder() throws Exception {
        // Files in place of the folders fail on every system, also for administrators.
        Path logs = logs(false);
        Files.createDirectories(logs.getParent());
        Files.writeString(logs, "file");
        Files.writeString(logs.resolveSibling("spawnhelm-logs"), "other");
        assertEquals(Optional.empty(), tryStart(AppStorage.inHome(home)));
        assertEquals("file", Files.readString(logs));
        assertEquals("other", Files.readString(logs.resolveSibling("spawnhelm-logs")));
    }

    /**
     * Versions between 1.2.1 and this one were never released, but some developers have such files.
     */
    @Test
    void leavesOlderLogFilesInDataFolder() throws Exception {
        Path data = Files.createDirectories(DataFolder.of(home));
        List<String> names = List.of(
                "latest.log",
                "spawnhelm-2020-01-01-1.log",
                "spawnhelm-2020-01-01-2.log.gz",
                "spawnhelm.0.log"
        );
        for (String name : names) {
            Files.writeString(data.resolve(name), name);
        }
        try (LogFile log = new LogFile(logs(false))) {
            assertEquals(Optional.empty(), tryStart(AppStorage.inHome(home)));
            assertTrue(log.read().contains(" started, Java "), log.read());
        }
        for (String name : names) {
            assertEquals(name, Files.readString(data.resolve(name)));
        }
    }

    @Test
    void startsOnDriveWithoutLocks() throws Exception {
        AppStorage storage = UnlockableDrive.storage(home);
        try (LogFile log = new LogFile(logs(false)); Startup startup = Startup.reserve(storage)) {
            startup.checkReserved();
            startup.startLog();
            assertTrue(startup.isUnprotected());
            assertTrue(log.read().contains(" WARN "), log.read());
            assertTrue(log.read().contains(": The drive does not support file locks"), log.read());
        }
    }

    @Test
    void failedStartLeavesLogToNextOne() throws Exception {
        AppStorage storage = AppStorage.inHome(home);
        try (LogFile log = new LogFile(logs(false))) {
            Startup failed = Startup.reserve(storage);
            failed.startLog();
            failed.close();
            Startup.reserve(AppStorage.inHome(home)).close();
            String before = log.read();
            LoggerFactory.getLogger(SpawnhelmApplicationTest.class).error("not in the file");
            assertEquals(before, log.read());
            assertEquals(Optional.empty(), tryStart(AppStorage.inHome(home)));
            assertEquals(2, log.read().lines().filter(line -> line.contains(" started, Java ")).count());
        }
    }

    /**
     * Starts and ends like the application, and returns the text key of the problem.
     */
    private static Optional<String> tryStart(AppStorage storage) {
        try (Startup startup = Startup.reserve(storage)) {
            startup.startLog();
            startup.checkReserved();
            return Optional.empty();
        } catch (UserException e) {
            return Optional.of(e.key());
        }
    }

    private void writeOldList() throws IOException {
        Files.writeString(Files.createDirectory(home.resolve(".spawnkeeper")).resolve("servers.json"), "[]");
    }
}
