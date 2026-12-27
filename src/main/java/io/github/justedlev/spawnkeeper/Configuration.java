package io.github.justedlev.spawnkeeper;

import io.github.justedlev.spawnkeeper.download.ServiceAddresses;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.LogFileName;
import io.github.justedlev.spawnkeeper.files.LogSettings;
import io.github.justedlev.spawnkeeper.server.ServerSettings;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Technical settings that have no place in the interface. The defaults are in {@code spawnkeeper.properties} in the
 * application, which also explains each value. A file with the same name next to the settings can change some of them.
 *
 * <p>Rules that protect data or check downloads do not belong here.
 *
 * <p>Services get only the group or the single values that they use, not this record. Do not log it, because an address
 * can contain a password.
 *
 * @param stallTimeout        how long a download may receive no data
 * @param releaseCheckTimeout how long the search for a new version of Spawnkeeper may take
 * @param backupRetryDelay    the time between a failed automatic backup and the next attempt
 * @param usageInterval       the time between two measurements of the resource usage
 * @param folderTimeout       how long to wait on Linux for the program that opens a folder
 */
public record Configuration(
        ServiceAddresses services,
        Duration stallTimeout,
        Duration releaseCheckTimeout,
        ServerSettings servers,
        Duration backupRetryDelay,
        Duration usageInterval,
        Duration folderTimeout,
        LogSettings logging
) {

    private static final String FILE = AppStorage.CONFIGURATION;

    /**
     * @param problems why some values of the user are not used, for the log
     */
    public record Loaded(Configuration configuration, List<String> problems) {
    }

    public static Configuration defaults() {
        return new Values(new Properties()).configuration();
    }

    /**
     * Reads the file of the user, which does not have to exist. A mistake in it never prevents the start.
     */
    public static Loaded load(Path file) {
        if (Files.notExists(file)) {
            return new Loaded(defaults(), List.of());
        }
        try {
            return parse(Files.readString(file));
        } catch (IOException e) {
            return new Loaded(
                    defaults(), List.of(FILE + " cannot be read, so the defaults are used: "
                    + e.getClass().getSimpleName())
            );
        }
    }

    static Loaded parse(String text) {
        Properties custom = new Properties();
        try {
            // Some Windows editors add this invisible character, which would become part of the first key.
            custom.load(new StringReader(text.startsWith("\uFEFF") ? text.substring(1) : text));
        } catch (IOException | IllegalArgumentException e) {
            return new Loaded(defaults(), List.of(FILE + " is damaged, so the defaults are used"));
        }
        renameOldKeys(custom);
        Values values = new Values(custom);
        Configuration configuration = values.configuration();
        return new Loaded(configuration, List.copyOf(values.problems));
    }

    /**
     * Until version 1.1.0, the settings of the log started with "log".
     */
    private static void renameOldKeys(Properties custom) {
        for (String name : List.of("file-size-kb", "level")) {
            Object value = custom.remove("log." + name);
            if (value != null) {
                custom.putIfAbsent("logging." + name, value);
            }
        }
    }

    /**
     * Takes each value from the user if it can be used, and otherwise from the defaults.
     */
    @RequiredArgsConstructor
    private static final class Values {

        private static final Properties DEFAULTS = readDefaults();
        /**
         * Settings of older versions that do not exist anymore.
         */
        private static final Set<String> REMOVED = Set.of("log.files", "logging.files");

        private final Properties custom;
        private final List<String> problems = new ArrayList<>();

        private static Properties readDefaults() {
            Properties defaults = new Properties();
            try (
                    InputStream input = Configuration.class.getResourceAsStream("/" + FILE);
                    Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)
            ) {
                defaults.load(reader);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return defaults;
        }

        /**
         * Reads the values in the order of the default file, because their mistakes are reported in this order.
         */
        private Configuration configuration() {
            reportUnknown();
            ServiceAddresses services = new ServiceAddresses(
                    address("service.mojang.url"),
                    folder("service.paper.url"),
                    folder("service.purpur.url"),
                    folder("service.fabric.url"),
                    folder("service.quilt.url"),
                    folder("service.forge.url"),
                    address("service.forge-promotions.url"),
                    folder("service.neoforge.url"),
                    folder("service.modrinth.url"),
                    address("service.releases.url")
            );
            Duration stallTimeout = Duration.ofSeconds(number("download.stall-timeout-seconds", 1, 3600));
            Duration releaseCheckTimeout = Duration.ofSeconds(number("release-check.timeout-seconds", 1, 3600));
            Duration saveTimeout = Duration.ofSeconds(number("backup.save-timeout-seconds", 1, 3600));
            Duration backupRetryDelay = Duration.ofMinutes(number("backup.retry-delay-minutes", 1, 1440));
            ServerSettings servers = new ServerSettings(
                    saveTimeout,
                    number("server.automatic-restarts", 0, 100),
                    Duration.ofMinutes(number("server.stable-uptime-minutes", 1, 1440)),
                    number("console.lines", 100, 100_000)
            );
            Duration usageInterval = Duration.ofMillis(number("usage.interval-millis", 250, 60_000));
            Duration folderTimeout = Duration.ofSeconds(number("folder.open-timeout-seconds", 1, 60));
            LogSettings logging = new LogSettings(
                    value(
                            "logging.file-name",
                            "a plain file name for Windows and Linux that Spawnkeeper does not use for another file",
                            LogFileName::parse
                    ),
                    number("logging.file-size-kb", 64, 102_400) * 1024,
                    number("logging.history-days", 1, 365),
                    number("logging.total-size-mb", 10, 10_000) * 1024L * 1024,
                    value(
                            "logging.level", "ERROR, WARN, INFO, or DEBUG",
                            text -> Optional.of(LogSettings.Level.valueOf(text.toUpperCase(Locale.ROOT)))
                    )
            );
            return new Configuration(
                    services, stallTimeout, releaseCheckTimeout, servers, backupRetryDelay, usageInterval,
                    folderTimeout, logging
            );
        }

        /**
         * After a mistake in the format, any text of the file can become a name, for example a part of an address with
         * a password. The log therefore gets only names that Spawnkeeper has used itself.
         */
        private void reportUnknown() {
            Set<String> unknown = new TreeSet<>(custom.stringPropertyNames());
            unknown.removeIf(DEFAULTS::containsKey);
            unknown.stream()
                    .filter(REMOVED::contains)
                    .forEach(key -> problems.add(FILE + ": unknown setting " + key));
            unknown.removeAll(REMOVED);
            if (!unknown.isEmpty()) {
                problems.add(FILE + ": unknown settings: " + unknown.size() + " (names left out)");
            }
        }

        private int number(String key, int lowest, int highest) {
            return value(
                    key, "a whole number from " + lowest + " to " + highest, text -> Optional.of(Integer.parseInt(text))
                            .filter(number -> number >= lowest && number <= highest)
            );
        }

        /**
         * Only HTTPS, because the services tell the application which files to download and how to check them.
         */
        private URI address(String key) {
            return value(
                    key, "an address that starts with https://", text -> Optional.of(URI.create(text))
                            .filter(uri -> "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null)
            );
        }

        /**
         * An address that others are added to. Without the slash, its last part would be replaced.
         */
        private URI folder(String key) {
            URI address = address(key);
            return address.toString().endsWith("/") ? address : URI.create(address + "/");
        }

        /**
         * The value itself is not reported, because an address can contain a password and log files are shared.
         */
        private <T> T value(String key, String expected, Function<String, Optional<T>> parser) {
            String text = custom.getProperty(key);
            if (text != null) {
                try {
                    Optional<T> value = parser.apply(text.trim());
                    if (value.isPresent()) {
                        return value.get();
                    }
                } catch (IllegalArgumentException e) {
                    // Reported below, like a value that is out of range.
                }
                problems.add(FILE + ": " + key + " must be " + expected + ", so the default is used");
            }
            return parser.apply(DEFAULTS.getProperty(key)).orElseThrow(() -> new IllegalStateException(key));
        }
    }
}
