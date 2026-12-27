package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.download.ServiceAddresses;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.LogSettings;
import io.github.justedlev.spawnkeeper.server.ServerSettings;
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
import java.util.ArrayList;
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

    /**
     * A setting with a value that is not the default.
     *
     * @param value  as in the file
     * @param result what the application gets
     * @param reader finds the result
     */
    private record Setting(String key, String value, Object result, Function<Configuration, Object> reader) {
    }

    /**
     * All settings, in the order in which their mistakes are reported. No two have the same result, so a mixed up pair
     * is noticed.
     */
    private static final List<Setting> SETTINGS = List.of(
            address("mojang", "/versions.json?beta=1", "", ServiceAddresses::mojang),
            address("paper", "/api", "/", ServiceAddresses::paper),
            address("purpur", "/api", "/", ServiceAddresses::purpur),
            address("fabric", "/api", "/", ServiceAddresses::fabric),
            address("quilt", "/api", "/", ServiceAddresses::quilt),
            address("forge", "/api", "/", ServiceAddresses::forge),
            address("forge-promotions", "/promotions.json", "", ServiceAddresses::forgePromotions),
            address("neoforge", "/api", "/", ServiceAddresses::neoForge),
            address("modrinth", "/api", "/", ServiceAddresses::modrinth),
            address("releases", "/releases?per_page=5", "", ServiceAddresses::releases),
            new Setting(
                    "download.stall-timeout-seconds", "31", Duration.ofSeconds(31), Configuration::stallTimeout
            ),
            new Setting(
                    "release-check.timeout-seconds", "16", Duration.ofSeconds(16), Configuration::releaseCheckTimeout
            ),
            server("backup.save-timeout-seconds", "61", Duration.ofSeconds(61), ServerSettings::saveTimeout),
            new Setting("backup.retry-delay-minutes", "62", Duration.ofMinutes(62), Configuration::backupRetryDelay),
            server("server.automatic-restarts", "4", 4, ServerSettings::automaticRestarts),
            server("server.stable-uptime-minutes", "11", Duration.ofMinutes(11), ServerSettings::stableUptime),
            server("console.lines", "5001", 5001, ServerSettings::consoleLines),
            new Setting("usage.interval-millis", "1001", Duration.ofMillis(1001), Configuration::usageInterval),
            new Setting("folder.open-timeout-seconds", "12", Duration.ofSeconds(12), Configuration::folderTimeout),
            logging("logging.file-name", "other.log", "other.log", LogSettings::fileName),
            logging("logging.file-size-kb", "1025", 1025 * 1024, LogSettings::fileSize),
            logging("logging.history-days", "32", 32, LogSettings::history),
            logging("logging.total-size-mb", "21", 21L * 1024 * 1024, LogSettings::totalSize),
            logging("logging.level", "WARN", LogSettings.Level.WARN, LogSettings::level)
    );

    @TempDir
    Path directory;

    private static Setting address(String service, String path, String added, Function<ServiceAddresses, URI> reader) {
        String address = "https://" + service + ".example.org" + path;
        return new Setting(
                "service." + service + ".url", address, URI.create(address + added),
                configuration -> reader.apply(configuration.services())
        );
    }

    private static Setting server(String key, String value, Object result, Function<ServerSettings, Object> reader) {
        return new Setting(key, value, result, configuration -> reader.apply(configuration.servers()));
    }

    private static Setting logging(String key, String value, Object result, Function<LogSettings, Object> reader) {
        return new Setting(key, value, result, configuration -> reader.apply(configuration.logging()));
    }

    private static List<Setting> settings() {
        return SETTINGS;
    }

    private static Setting setting(String key) {
        return SETTINGS.stream().filter(setting -> setting.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void knowsAllSettingsOfFile() throws Exception {
        Properties defaults = new Properties();
        try (InputStream input = Configuration.class.getResourceAsStream("/spawnkeeper.properties")) {
            defaults.load(input);
        }
        assertEquals(
                defaults.stringPropertyNames(), SETTINGS.stream().map(Setting::key).collect(Collectors.toSet())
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
                    setting == changed ? setting.result() : before, setting.reader().apply(loaded.configuration()),
                    setting.key()
            );
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\uFEFF"})
    void changesAllSettings(String start) throws Exception {
        String content = SETTINGS.stream()
                .map(setting -> setting.key() + "=" + setting.value())
                .collect(Collectors.joining("\n", start, "\n"));
        Path file = Files.writeString(directory.resolve("spawnkeeper.properties"), content);
        Configuration.Loaded loaded = Configuration.load(file);
        assertEquals(List.of(), loaded.problems());
        for (Setting setting : SETTINGS) {
            assertEquals(setting.result(), setting.reader().apply(loaded.configuration()), setting.key());
        }
        assertEquals(content, Files.readString(file));
    }

    /**
     * The results are durations, or numbers.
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
                    "logging.total-size-mb, 10, 10000, 10485760, 10485760000"
            }
    )
    void limitsNumbers(String key, int lowest, int highest, String lowestResult, String highestResult) {
        Function<Configuration, Object> reader = setting(key).reader();
        Configuration.Loaded low = Configuration.parse(key + "=" + lowest);
        assertEquals(List.of(), low.problems());
        assertEquals(lowestResult, reader.apply(low.configuration()).toString());
        Configuration.Loaded high = Configuration.parse(key + "=" + highest);
        assertEquals(List.of(), high.problems());
        assertEquals(highestResult, reader.apply(high.configuration()).toString());
        for (int wrong : List.of(lowest - 1, highest + 1)) {
            Configuration.Loaded loaded = Configuration.parse(key + "=" + wrong);
            assertEquals(
                    List.of("spawnkeeper.properties: " + key + " must be a whole number from " + lowest + " to "
                            + highest + ", so the default is used"), loaded.problems()
            );
            assertEquals(Configuration.defaults(), loaded.configuration());
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"mojang", "paper", "purpur", "fabric", "quilt", "forge", "forge-promotions", "neoforge",
                    "modrinth", "releases"}
    )
    void refusesUnprotectedAddresses(String service) {
        Configuration.Loaded loaded = Configuration.parse("service." + service + ".url=http://secret.example.org/");
        assertEquals(
                List.of("spawnkeeper.properties: service." + service + ".url must be an address that starts with "
                        + "https://, so the default is used"), loaded.problems()
        );
        assertEquals(Configuration.defaults(), loaded.configuration());
    }

    /**
     * The names come first, and then the values in the order of the settings, not in that of the user's file.
     */
    @Test
    void reportsAllMistakesInOrder() {
        List<String> lines = new ArrayList<>(SETTINGS.stream()
                .map(setting -> setting.key() + "=" + (setting.key().equals("logging.file-name") ? "a/b" : "secret"))
                .toList()
                .reversed());
        lines.addAll(List.of("logging.files=5", "log.files=5", "secret=1"));
        Configuration.Loaded loaded = Configuration.parse(String.join("\n", lines));
        String address = "an address that starts with https://";
        List<String> expected = Stream.concat(
                Stream.of("unknown setting log.files", "unknown setting logging.files",
                        "unknown settings: 1 (names left out)"),
                Stream.of(
                        "service.mojang.url must be " + address, "service.paper.url must be " + address,
                        "service.purpur.url must be " + address, "service.fabric.url must be " + address,
                        "service.quilt.url must be " + address, "service.forge.url must be " + address,
                        "service.forge-promotions.url must be " + address, "service.neoforge.url must be " + address,
                        "service.modrinth.url must be " + address, "service.releases.url must be " + address,
                        "download.stall-timeout-seconds must be a whole number from 1 to 3600",
                        "release-check.timeout-seconds must be a whole number from 1 to 3600",
                        "backup.save-timeout-seconds must be a whole number from 1 to 3600",
                        "backup.retry-delay-minutes must be a whole number from 1 to 1440",
                        "server.automatic-restarts must be a whole number from 0 to 100",
                        "server.stable-uptime-minutes must be a whole number from 1 to 1440",
                        "console.lines must be a whole number from 100 to 100000",
                        "usage.interval-millis must be a whole number from 250 to 60000",
                        "folder.open-timeout-seconds must be a whole number from 1 to 60",
                        "logging.file-name must be a plain file name for Windows and Linux that Spawnkeeper does not "
                                + "use for another file",
                        "logging.file-size-kb must be a whole number from 64 to 102400",
                        "logging.history-days must be a whole number from 1 to 365",
                        "logging.total-size-mb must be a whole number from 10 to 10000",
                        "logging.level must be ERROR, WARN, INFO, or DEBUG"
                ).map(problem -> problem + ", so the default is used")
        ).map(problem -> "spawnkeeper.properties: " + problem).toList();
        assertEquals(expected, loaded.problems());
        assertEquals(Configuration.defaults(), loaded.configuration());
    }

    /**
     * These are the values that the application had before they could be changed.
     */
    @Test
    void hasDefaults() {
        assertEquals(
                new Configuration(
                        new ServiceAddresses(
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
                                URI.create("https://api.github.com/repos/justedlev/spawnkeeper/releases?per_page=20")
                        ),
                        Duration.ofSeconds(30), Duration.ofSeconds(15),
                        new ServerSettings(Duration.ofSeconds(60), 3, Duration.ofMinutes(10), 5000),
                        Duration.ofHours(1), Duration.ofSeconds(1), Duration.ofSeconds(10),
                        new LogSettings("latest.log", 1024 * 1024, 30, 20L * 1024 * 1024, LogSettings.Level.INFO)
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
        assertEquals(Duration.ofMinutes(5), loaded.configuration().servers().saveTimeout());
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
        ServerSettings servers = Configuration.defaults().servers();
        assertEquals(servers.consoleLines(), loaded.configuration().servers().consoleLines());
        assertEquals(servers.automaticRestarts(), loaded.configuration().servers().automaticRestarts());
        assertEquals(Configuration.defaults().services().paper(), loaded.configuration().services().paper());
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
                List.of("spawnkeeper.properties: logging.level must be ERROR, WARN, INFO, or DEBUG, "
                        + "so the default is used"), loaded.problems()
        );
        assertEquals(LogSettings.Level.INFO, loaded.configuration().logging().level());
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
        assertEquals(longest, Configuration.parse("logging.file-name=" + longest).configuration().logging().fileName());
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
        assertEquals("latest.log", loaded.configuration().logging().fileName());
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
                .logging().totalSize());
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
        assertEquals(LogSettings.Level.DEBUG, old.configuration().logging().level());
        assertEquals(64 * 1024, old.configuration().logging().fileSize());
        Configuration.Loaded both = Configuration.parse("log.level=DEBUG\nlogging.level=WARN\n");
        assertEquals(LogSettings.Level.WARN, both.configuration().logging().level());
        Configuration.Loaded sizes = Configuration.parse("logging.file-size-kb=65\nlog.file-size-kb=64\n");
        assertEquals(65 * 1024, sizes.configuration().logging().fileSize());
        // The new name counts, even if its value is wrong.
        Configuration.Loaded wrong = Configuration.parse("logging.file-size-kb=1\nlog.file-size-kb=64\n");
        assertEquals(1, wrong.problems().size());
        assertEquals(Configuration.defaults(), wrong.configuration());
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
        assertEquals(URI.create("https://example.org/api/v2/search"), changed.services().modrinth().resolve("search"));
    }
}
