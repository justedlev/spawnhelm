package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.files.AppStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigurationTest {

    @TempDir
    Path directory;

    /**
     * These are the values that the application had before they could be changed.
     */
    @Test
    void hasDefaults() {
        assertEquals(
                new Configuration(
                        URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"),
                        URI.create("https://fill.papermc.io/"),
                        URI.create("https://api.purpurmc.org/"),
                        URI.create("https://meta.fabricmc.net/"),
                        URI.create("https://meta.quiltmc.org/"),
                        URI.create("https://maven.minecraftforge.net/"),
                        URI.create("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"),
                        URI.create("https://maven.neoforged.net/releases/"),
                        URI.create("https://api.modrinth.com/v2/"),
                        URI.create("https://api.github.com/repos/justedlev/spawnkeeper/releases?per_page=20"),
                        Duration.ofSeconds(30), Duration.ofSeconds(15), Duration.ofSeconds(60), Duration.ofHours(1),
                        3, Duration.ofMinutes(10), 5000, Duration.ofSeconds(1), Duration.ofSeconds(10),
                        "latest.log", 1024 * 1024, 30, 20L * 1024 * 1024, Configuration.LogLevel.INFO
                ), Configuration.defaults()
        );
    }

    @Test
    void worksWithoutFile() throws Exception {
        Path file = AppStorage.inHome(directory).configurationFile();
        assertEquals(new Configuration.Loaded(Configuration.defaults(), List.of()), Configuration.load(file));
        assertFalse(Files.exists(file));
    }

    @Test
    void changesOnlyGivenValues() {
        Configuration.Loaded loaded = Configuration.parse("# Slow disk\r\nbackup.save-timeout-seconds = 300 \r\n");
        assertEquals(List.of(), loaded.problems());
        assertEquals(Duration.ofMinutes(5), loaded.configuration().saveTimeout());
        assertEquals(Configuration.defaults().stallTimeout(), loaded.configuration().stallTimeout());
    }

    @Test
    void readsFileInPortableFolder() throws Exception {
        Path file = AppStorage.portable(directory).configurationFile();
        assertEquals(directory.toAbsolutePath().resolve("data/spawnkeeper.properties"), file);
        Files.createDirectories(file.getParent());
        // Some Windows editors begin a file with this character.
        Files.writeString(file, "\uFEFFconsole.lines=100000\n");
        Configuration.Loaded loaded = Configuration.load(file);
        assertEquals(List.of(), loaded.problems());
        assertEquals(100_000, loaded.configuration().consoleLines());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"console.lines=99", "console.lines=100001", "console.lines=many", "console.lines=",
                    "console.lines=99999999999", "server.automatic-restarts=-1", "service.paper.url=http://fill.papermc.io/",
                    "service.paper.url=file:///secret", "service.paper.url=https:/secret",
                    "service.paper.url=https://a b/secret", "service.paper.url="}
    )
    void reportsWrongValuesAndUsesDefaults(String line) {
        Configuration.Loaded loaded = Configuration.parse(line + "\nlog.file-size-kb=64\n");
        assertEquals(1, loaded.problems().size());
        String problem = loaded.problems().get(0);
        assertTrue(problem.contains(line.substring(0, line.indexOf('='))), problem);
        // The log can become public.
        assertFalse(problem.contains("secret"), problem);
        assertEquals(64 * 1024, loaded.configuration().logFileSize());
        assertEquals(Configuration.defaults().consoleLines(), loaded.configuration().consoleLines());
        assertEquals(Configuration.defaults().automaticRestarts(), loaded.configuration().automaticRestarts());
        assertEquals(Configuration.defaults().paper(), loaded.configuration().paper());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBUG", "debug", " Debug "})
    void readsLogLevel(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.level=" + value + "\n");
        assertEquals(List.of(), loaded.problems());
        assertEquals(Configuration.LogLevel.DEBUG, loaded.configuration().logLevel());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "secret", "SEVERE", "INFO,DEBUG", "1"})
    void usesDefaultForWrongLogLevel(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.level=" + value + "\n");
        assertEquals(
                List.of("spawnkeeper.properties: logging.level must be ERROR, WARN, INFO, or DEBUG, "
                        + "so the default is used"), loaded.problems()
        );
        assertEquals(Configuration.LogLevel.INFO, loaded.configuration().logLevel());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"spawnkeeper.log", " my log.txt ", "log", ".hidden", "100% [a+b] (c)$&d.log", "log.1.txt",
                    "servers.json.log", "console.log", "com10.log", "null.log", "2026-01-15",
                    "latest.log.1", "spawnkeeper-2026.log", "my-spawnkeeper-2026-01-15-1.log"}
    )
    void readsNameOfLogFile(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.file-name=" + value + "\n");
        assertEquals(List.of(), loaded.problems());
        assertEquals(value.trim(), loaded.configuration().logFileName());
    }

    /**
     * Two backslashes are one in this file, and the last names use its notation for special characters.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {"", ".", "..", "...", "secret.", "../secret.log", "logs/secret.log", "/secret.log",
                    "logs\\\\secret.log", "C:secret.log", "secret?.log", "secret*.log", "<secret>.log", "secret|.log",
                    "\"secret\".log", "CON", "con.log", "Nul.secret.log", "aux .log", "prn", "COM1", "lpt9.log",
                    "com\\u00B9.log", "CONOUT$", "servers.json", "Servers.JSON", "backups.json", "settings.json",
                    "spawnkeeper.lock", "spawnkeeper.properties", "spawnkeeper.0.log", "Spawnkeeper.1.LOG",
                    "spawnkeeper-2026-01-15-1.log.gz", "Spawnkeeper-2026-01-15-12.LOG",
                    "spawnkeeper-2026-01-15-1.log.gz.tmp", "spawnkeeper-2026-01-15-1.log.txt",
                    "${hostName}.log", "{secret}.log", "secret{.log", "secret}.log", "secret\\u0000.log", "secret\\n.log", "secret\\u007F.log",
                    "secret.log\\u2003"}
    )
    void usesDefaultForWrongNameOfLogFile(String value) {
        assertRefusesNameOfLogFile(value);
    }

    @Test
    void limitsLengthOfNameOfLogFile() {
        String longest = "x".repeat(200);
        assertEquals(longest, Configuration.parse("logging.file-name=" + longest).configuration().logFileName());
        assertRefusesNameOfLogFile(longest + "x");
        // Linux counts bytes, and this character has two.
        assertRefusesNameOfLogFile("\\u00E9".repeat(101));
    }

    private static void assertRefusesNameOfLogFile(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.file-name=" + value + "\n");
        assertEquals(
                List.of("spawnkeeper.properties: logging.file-name must be a plain file name for Windows and Linux "
                        + "that Spawnkeeper does not use for another file, so the default is used"), loaded.problems()
        );
        assertEquals("latest.log", loaded.configuration().logFileName());
    }

    @ParameterizedTest
    @CsvSource({"history-days, 1, 365", "total-size-mb, 10, 10000"})
    void limitsArchives(String name, int lowest, int highest) {
        for (int allowed : List.of(lowest, highest)) {
            assertEquals(List.of(), Configuration.parse("logging." + name + "=" + allowed).problems());
        }
        for (int wrong : List.of(lowest - 1, highest + 1)) {
            Configuration.Loaded loaded = Configuration.parse("logging." + name + "=" + wrong);
            assertEquals(1, loaded.problems().size());
            assertEquals(Configuration.defaults(), loaded.configuration());
        }
        // More bytes than an int can count.
        assertEquals(10_000L * 1024 * 1024, Configuration.parse("logging.total-size-mb=10000").configuration()
                .logTotalSize());
    }

    /**
     * Version 1.2.0 and earlier had a number of files.
     */
    @ParameterizedTest
    @ValueSource(strings = {"log.files", "logging.files"})
    void reportsRemovedSetting(String name) {
        Configuration.Loaded loaded = Configuration.parse(name + "=5");
        assertEquals(List.of("spawnkeeper.properties: unknown setting " + name), loaded.problems());
    }

    @Test
    void readsOldNamesOfLogSettings() {
        Configuration.Loaded old = Configuration.parse("log.level=DEBUG\nlog.file-size-kb=64\n");
        assertEquals(List.of(), old.problems());
        assertEquals(Configuration.LogLevel.DEBUG, old.configuration().logLevel());
        assertEquals(64 * 1024, old.configuration().logFileSize());
        Configuration.Loaded both = Configuration.parse("log.level=DEBUG\nlogging.level=WARN\n");
        assertEquals(Configuration.LogLevel.WARN, both.configuration().logLevel());
    }

    @Test
    void reportsUnknownKeys() {
        // The second line is a value that continues without the backslash, so its beginning becomes a name.
        Configuration.Loaded loaded = Configuration.parse("console.line=200\nhttps://anna:hunter2@example.org/\n");
        assertEquals(List.of("spawnkeeper.properties: unknown settings: 2 (names left out)"), loaded.problems());
        assertEquals(Configuration.defaults(), loaded.configuration());
    }

    @Test
    void usesDefaultsIfFileCannotBeRead() throws Exception {
        assertEquals(Configuration.defaults(), Configuration.load(directory).configuration());
        assertEquals(1, Configuration.load(directory).problems().size());
        Path file = directory.resolve("spawnkeeper.properties");
        byte[] content = "console.lines=200\n# caf\u00e9".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(file, content);
        assertEquals(1, Configuration.load(file).problems().size());
        assertArrayEquals(content, Files.readAllBytes(file));
        Configuration.Loaded damaged = Configuration.parse("logging.level=DEBUG\nconsole.lines=\\uZZZZ\n");
        assertEquals(Configuration.defaults(), damaged.configuration());
        assertEquals(1, damaged.problems().size());
    }

    /**
     * Other addresses are added to these. Without the slash, the last part would be lost.
     */
    @Test
    void addsMissingSlashToServices() {
        Configuration changed = Configuration.parse("service.modrinth.url=https://example.org/api/v2").configuration();
        assertEquals(URI.create("https://example.org/api/v2/search"), changed.modrinth().resolve("search"));
    }
}
