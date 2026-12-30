package io.github.justedlev.spawnhelm;

import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.LogSettings;
import io.github.justedlev.spawnhelm.server.ServerSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigurationTest {

    private static final String ADDRESS = "an address that starts with https://";

    /**
     * A setting with a value that is not the default.
     *
     * @param value    as in the file
     * @param result   what the application gets
     * @param expected describes the allowed values in a warning
     * @param reader   finds the result
     */
    private record Setting(
            String key,
            String value,
            Object result,
            String expected,
            Function<Configuration, Object> reader
    ) {
    }

    /**
     * All settings, in the order in which their mistakes are reported. No two have the same result, so a mixed up pair
     * is noticed.
     */
    private static final List<Setting> SETTINGS = List.of(
            address("mojang", "/versions.json?beta=1", "", DownloadSettings::mojang),
            address("paper", "/api", "/", DownloadSettings::paper),
            address("purpur", "/api", "/", DownloadSettings::purpur),
            address("fabric", "/api", "/", DownloadSettings::fabric),
            address("quilt", "/api", "/", DownloadSettings::quilt),
            address("forge", "/api", "/", DownloadSettings::forge),
            address("forge-promotions", "/promotions.json", "", DownloadSettings::forgePromotions),
            address("neoforge", "/api", "/", DownloadSettings::neoForge),
            address("modrinth", "/api", "/", DownloadSettings::modrinth),
            address("releases", "/releases?per_page=5", "", DownloadSettings::releases),
            new Setting(
                    "download.stall-timeout-seconds",
                    "31",
                    Duration.ofSeconds(31),
                    range(1, 3600),
                    configuration -> configuration.downloads().stallTimeout()
            ),
            new Setting(
                    "release-check.timeout-seconds",
                    "16",
                    Duration.ofSeconds(16),
                    range(1, 3600),
                    configuration -> configuration.downloads().releaseCheckTimeout()
            ),
            new Setting(
                    "backup.save-timeout-seconds",
                    "61",
                    Duration.ofSeconds(61),
                    range(1, 3600),
                    configuration -> configuration.servers().saveTimeout()
            ),
            new Setting(
                    "backup.retry-delay-minutes",
                    "62",
                    Duration.ofMinutes(62),
                    range(1, 1440),
                    configuration -> configuration.servers().backupRetryDelay()
            ),
            new Setting(
                    "server.automatic-restarts",
                    "4",
                    4,
                    range(0, 100),
                    configuration -> configuration.servers().automaticRestarts()
            ),
            new Setting(
                    "server.stable-uptime-minutes",
                    "11",
                    Duration.ofMinutes(11),
                    range(1, 1440),
                    configuration -> configuration.servers().stableUptime()
            ),
            new Setting(
                    "console.lines",
                    "5001",
                    5001,
                    range(100, 100_000),
                    configuration -> configuration.servers().consoleLines()
            ),
            new Setting(
                    "usage.interval-millis",
                    "1001",
                    Duration.ofMillis(1001),
                    range(250, 60_000),
                    configuration -> configuration.servers().usageInterval()
            ),
            new Setting(
                    "folder.open-timeout-seconds",
                    "12",
                    Duration.ofSeconds(12),
                    range(1, 60),
                    Configuration::folderTimeout
            ),
            new Setting(
                    "logging.file-name",
                    "other.log",
                    "other.log",
                    "a plain file name for Windows and Linux that Spawnhelm does not use for another file",
                    configuration -> configuration.logging().fileName()
            ),
            new Setting(
                    "logging.file-size-kb",
                    "1025",
                    1025 * 1024,
                    range(64, 102_400),
                    configuration -> configuration.logging().fileSize()
            ),
            new Setting(
                    "logging.history-days",
                    "32",
                    32,
                    range(1, 365),
                    configuration -> configuration.logging().historyDays()
            ),
            new Setting(
                    "logging.total-size-mb",
                    "21",
                    21L * 1024 * 1024,
                    range(10, 10_000),
                    configuration -> configuration.logging().totalSize()
            ),
            new Setting(
                    "logging.level",
                    "WARN",
                    LogSettings.Level.WARN,
                    "ERROR, WARN, INFO, or DEBUG",
                    configuration -> configuration.logging().level()
            )
    );

    @TempDir
    Path directory;

    /**
     * @param added what the application adds to the address
     */
    private static Setting address(String service, String path, String added, Function<DownloadSettings, URI> reader) {
        String address = "https://" + service + ".example.org" + path;
        return new Setting(
                "service." + service + ".url",
                address,
                URI.create(address + added),
                ADDRESS,
                configuration -> reader.apply(configuration.downloads())
        );
    }

    private static String range(int lowest, int highest) {
        return "a whole number from " + lowest + " to " + highest;
    }

    private static List<Setting> settings() {
        return SETTINGS;
    }

    private static Stream<Setting> addresses() {
        return SETTINGS.stream().filter(setting -> setting.expected().equals(ADDRESS));
    }

    private static String problem(Setting setting) {
        return "spawnhelm.properties: " + setting.key() + " must be " + setting.expected()
                + ", so the default is used";
    }

    @Test
    void knowsAllSettingsOfFile() throws Exception {
        Properties defaults = new Properties();
        try (InputStream input = Configuration.class.getResourceAsStream("/spawnhelm.properties")) {
            defaults.load(input);
        }
        assertEquals(
                defaults.stringPropertyNames(),
                SETTINGS.stream().map(Setting::key).collect(Collectors.toSet())
        );
        assertEquals(SETTINGS.size(), SETTINGS.stream().map(Setting::result).distinct().count());
    }

    /**
     * Many settings have the same type, so the compiler does not notice if two are mixed up.
     */
    @ParameterizedTest
    @MethodSource("settings")
    void changesOnlyOneSetting(Setting changed) {
        Configuration.Loaded loaded = Configuration.parse(changed.key() + "=" + changed.value());
        assertEquals(List.of(), loaded.problems());
        for (Setting setting : SETTINGS) {
            Object before = setting.reader().apply(Configuration.defaults());
            assertNotEquals(setting.result(), before, setting.key());
            assertEquals(
                    setting == changed ? setting.result() : before,
                    setting.reader().apply(loaded.configuration()),
                    setting.key()
            );
        }
    }

    /**
     * Some Windows editors begin a file with the second character.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "\uFEFF"})
    void changesAllSettings(String start) throws Exception {
        String content = SETTINGS.stream()
                .map(setting -> setting.key() + "=" + setting.value())
                .collect(Collectors.joining("\n", start, "\n"));
        Path file = Files.writeString(directory.resolve("spawnhelm.properties"), content);
        Configuration.Loaded loaded = Configuration.load(file);
        assertEquals(List.of(), loaded.problems());
        for (Setting setting : SETTINGS) {
            assertEquals(setting.result(), setting.reader().apply(loaded.configuration()), setting.key());
        }
        assertEquals(content, Files.readString(file));
    }

    /**
     * The results are durations or numbers.
     */
    @ParameterizedTest
    @CsvSource(
            {
                    "download.stall-timeout-seconds, 1, 3600, PT1S, PT1H",
                    "release-check.timeout-seconds, 1, 3600, PT1S, PT1H",
                    "backup.save-timeout-seconds, 1, 3600, PT1S, PT1H",
                    "backup.retry-delay-minutes, 1, 1440, PT1M, PT24H",
                    "server.automatic-restarts, 0, 100, 0, 100",
                    "server.stable-uptime-minutes, 1, 1440, PT1M, PT24H",
                    "console.lines, 100, 100000, 100, 100000",
                    "usage.interval-millis, 250, 60000, PT0.25S, PT1M",
                    "folder.open-timeout-seconds, 1, 60, PT1S, PT1M",
                    "logging.file-size-kb, 64, 102400, 65536, 104857600",
                    "logging.history-days, 1, 365, 1, 365",
                    // More bytes than an int can count.
                    "logging.total-size-mb, 10, 10000, 10485760, 10485760000"
            }
    )
    void limitsNumbers(String key, int lowest, int highest, String lowestResult, String highestResult) {
        Setting setting = SETTINGS.stream().filter(known -> known.key().equals(key)).findFirst().orElseThrow();
        Configuration.Loaded low = Configuration.parse(key + "=" + lowest);
        assertEquals(List.of(), low.problems());
        assertEquals(lowestResult, setting.reader().apply(low.configuration()).toString());
        Configuration.Loaded high = Configuration.parse(key + "=" + highest);
        assertEquals(List.of(), high.problems());
        assertEquals(highestResult, setting.reader().apply(high.configuration()).toString());
        for (int wrong : List.of(lowest - 1, highest + 1)) {
            Configuration.Loaded loaded = Configuration.parse(key + "=" + wrong);
            assertEquals(List.of(problem(setting)), loaded.problems());
            assertEquals(Configuration.defaults(), loaded.configuration());
        }
    }

    @ParameterizedTest
    @MethodSource("addresses")
    void refusesUnprotectedAddresses(Setting service) {
        Configuration.Loaded loaded = Configuration.parse(service.key() + "=http://secret.example.org/");
        assertEquals(List.of(problem(service)), loaded.problems());
        assertEquals(Configuration.defaults(), loaded.configuration());
    }

    /**
     * The names come first, and then the values in the order of the settings, not in that of the user's file.
     */
    @Test
    void reportsAllMistakesInOrder() {
        String values = SETTINGS.reversed().stream()
                .map(setting -> setting.key() + "=secret/\n")
                .collect(Collectors.joining());
        Configuration.Loaded loaded = Configuration.parse(values + "log.files=5\nsecret=1\n");
        assertEquals(
                Stream.concat(
                        Stream.of(
                                "spawnhelm.properties: logging.files has no effect anymore, "
                                        + "use logging.history-days and logging.total-size-mb",
                                "spawnhelm.properties: 1 unknown setting"
                        ),
                        SETTINGS.stream().map(ConfigurationTest::problem)
                ).toList(),
                loaded.problems()
        );
        assertEquals(Configuration.defaults(), loaded.configuration());
    }

    /**
     * These are the values that the application had before they could be changed.
     */
    @Test
    void hasDefaults() {
        assertEquals(
                new Configuration(
                        new DownloadSettings(
                                URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"),
                                URI.create("https://fill.papermc.io/"),
                                URI.create("https://api.purpurmc.org/"),
                                URI.create("https://meta.fabricmc.net/"),
                                URI.create("https://meta.quiltmc.org/"),
                                URI.create("https://maven.minecraftforge.net/"),
                                URI.create("https://files.minecraftforge.net/net/minecraftforge/forge/"
                                        + "promotions_slim.json"),
                                URI.create("https://maven.neoforged.net/releases/"),
                                URI.create("https://api.modrinth.com/v2/"),
                                URI.create("https://api.github.com/repos/justedlev/spawnhelm/releases?per_page=20"),
                                Duration.ofSeconds(30),
                                Duration.ofSeconds(15)
                        ),
                        new ServerSettings(
                                Duration.ofSeconds(60),
                                Duration.ofHours(1),
                                3,
                                Duration.ofMinutes(10),
                                5000,
                                Duration.ofSeconds(1)
                        ),
                        Duration.ofSeconds(10),
                        new LogSettings("latest.log", 1024 * 1024, 30, 20L * 1024 * 1024, LogSettings.Level.INFO)
                ),
                Configuration.defaults()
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
        assertEquals(Duration.ofMinutes(5), loaded.configuration().servers().saveTimeout());
        assertEquals(
                Configuration.defaults().downloads().stallTimeout(),
                loaded.configuration().downloads().stallTimeout()
        );
    }

    @Test
    void readsFileInPortableFolder() throws Exception {
        Path file = AppStorage.portable(directory).configurationFile();
        assertEquals(directory.toAbsolutePath().resolve("data/spawnhelm.properties"), file);
        Files.createDirectories(file.getParent());
        // Some Windows editors begin a file with this character.
        Files.writeString(file, "\uFEFFconsole.lines=100000\n");
        Configuration.Loaded loaded = Configuration.load(file);
        assertEquals(List.of(), loaded.problems());
        assertEquals(100_000, loaded.configuration().servers().consoleLines());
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
        assertEquals(64 * 1024, loaded.configuration().logging().fileSize());
        assertEquals(
                Configuration.defaults().servers().consoleLines(),
                loaded.configuration().servers().consoleLines()
        );
        assertEquals(
                Configuration.defaults().servers().automaticRestarts(),
                loaded.configuration().servers().automaticRestarts()
        );
        assertEquals(Configuration.defaults().downloads().paper(), loaded.configuration().downloads().paper());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBUG", "debug", " Debug "})
    void readsLogLevel(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.level=" + value + "\n");
        assertEquals(List.of(), loaded.problems());
        assertEquals(LogSettings.Level.DEBUG, loaded.configuration().logging().level());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "secret", "SEVERE", "INFO,DEBUG", "1"})
    void usesDefaultForWrongLogLevel(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.level=" + value + "\n");
        assertEquals(
                List.of("spawnhelm.properties: logging.level must be ERROR, WARN, INFO, or DEBUG, "
                        + "so the default is used"),
                loaded.problems()
        );
        assertEquals(LogSettings.Level.INFO, loaded.configuration().logging().level());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"spawnhelm.log", " my log.txt ", "log", ".hidden", "100% [a+b] (c)$&{d}.log", "log.1.txt",
                    "servers.json.log", "console.log", "com10.log", "null.log", "2026-01-15", "${hostName}.log",
                    "latest.log.1", "spawnhelm-2026.log", "my-spawnhelm-2026-01-15-1.log"}
    )
    void readsNameOfLogFile(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.file-name=" + value + "\n");
        assertEquals(List.of(), loaded.problems());
        assertEquals(value.trim(), loaded.configuration().logging().fileName());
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
                    "spawnhelm.lock", "spawnhelm.properties", "spawnhelm.0.log", "Spawnhelm.1.LOG", "spawnkeeper.0.log",
                    "Spawnkeeper.12.Log", "spawnkeeper.properties", "Spawnkeeper.lock",
                    "spawnhelm-2026-01-15-1.log", "Spawnhelm-2026-01-15-12.LOG.gz",
                    "spawnhelm-2026-01-15-1.log.gz.tmp", "secret\\u0000.log",
                    "secret\\n.log", "secret\\u007F.log", "secret.log\\u2003"}
    )
    void usesDefaultForWrongNameOfLogFile(String value) {
        assertRefusesNameOfLogFile(value);
    }

    @Test
    void limitsLengthOfNameOfLogFile() {
        String longest = "x".repeat(200);
        assertEquals(longest, Configuration.parse("logging.file-name=" + longest).configuration().logging().fileName());
        assertRefusesNameOfLogFile(longest + "x");
        // Linux counts bytes, and this character has two.
        assertRefusesNameOfLogFile("\\u00E9".repeat(101));
    }

    private static void assertRefusesNameOfLogFile(String value) {
        Configuration.Loaded loaded = Configuration.parse("logging.file-name=" + value + "\n");
        assertEquals(
                List.of("spawnhelm.properties: logging.file-name must be a plain file name for Windows and Linux "
                        + "that Spawnhelm does not use for another file, so the default is used"),
                loaded.problems()
        );
        assertEquals("latest.log", loaded.configuration().logging().fileName());
    }

    @Test
    void readsOldNamesOfLogSettings() {
        Configuration.Loaded old = Configuration.parse("log.level=DEBUG\nlog.file-size-kb=64\n");
        assertEquals(List.of(), old.problems());
        assertEquals(LogSettings.Level.DEBUG, old.configuration().logging().level());
        assertEquals(64 * 1024, old.configuration().logging().fileSize());
        Configuration.Loaded both = Configuration.parse("log.level=DEBUG\nlogging.level=WARN\n");
        assertEquals(LogSettings.Level.WARN, both.configuration().logging().level());
        // The new name counts, even if its value is wrong.
        Configuration.Loaded wrong = Configuration.parse("logging.file-size-kb=1\nlog.file-size-kb=64\n");
        assertEquals(1, wrong.problems().size());
        assertEquals(Configuration.defaults(), wrong.configuration());
    }

    /**
     * Until version 1.2.1, the user could choose the number of files. The first name is from version 1.1.0.
     */
    @ParameterizedTest
    @ValueSource(strings = {"log.files", "logging.files"})
    void explainsRemovedNumberOfFiles(String name) {
        Configuration.Loaded loaded = Configuration.parse(name + "=5\nlogging.level=DEBUG");
        assertEquals(
                List.of("spawnhelm.properties: logging.files has no effect anymore, "
                        + "use logging.history-days and logging.total-size-mb"),
                loaded.problems()
        );
        assertEquals(LogSettings.Level.DEBUG, loaded.configuration().logging().level());
    }

    @Test
    void countsUnknownKeys() {
        Configuration.Loaded loaded = Configuration.parse("console.line=200\n");
        assertEquals(List.of("spawnhelm.properties: 1 unknown setting"), loaded.problems());
        assertEquals(Configuration.defaults(), loaded.configuration());
        // Without the separator, the beginning of a line becomes a name.
        assertEquals(
                List.of("spawnhelm.properties: 2 unknown settings"),
                Configuration.parse("console.line=200\nMarker225 text\n").problems()
        );
    }

    @Test
    void usesDefaultsIfFileCannotBeRead() throws Exception {
        assertEquals(Configuration.defaults(), Configuration.load(directory).configuration());
        assertEquals(1, Configuration.load(directory).problems().size());
        Path file = directory.resolve("spawnhelm.properties");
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
        assertEquals(URI.create("https://example.org/api/v2/search"), changed.downloads().modrinth().resolve("search"));
    }
}
