package io.github.justedlev.spawnkeeper.files;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.model.BackupSchedule;
import io.github.justedlev.spawnkeeper.model.ServerProfile;
import io.github.justedlev.spawnkeeper.model.Theme;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Saves the application data as JSON files, and knows all places where they are.
 *
 * <p>An installed version keeps the data in the folder of the servers, and the settings in the installation folder if
 * it is writable.
 *
 * <p>The portable version keeps everything in its own folder. Paths inside that folder are saved relative to it, so
 * they stay correct when the folder is moved.
 */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class AppStorage {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * Set by {@code packaging/build-installer.sh} to the application folder, only in the portable version.
     */
    private static final String PORTABLE_PROPERTY = "spawnkeeper.portable";
    /**
     * Set by the launcher that jpackage creates, to its own path.
     */
    private static final String LAUNCHER_PROPERTY = "jpackage.app-path";
    static final String SERVERS = "servers.json";
    /**
     * Separate from the servers, so that an older version, which does not know these settings, keeps them.
     */
    static final String BACKUPS = "backups.json";
    private static final String SETTINGS = "settings.json";
    /**
     * The technical settings, which {@code Configuration} reads.
     */
    public static final String CONFIGURATION = "spawnkeeper.properties";
    static final List<String> SETTINGS_FILES = List.of(SETTINGS, CONFIGURATION);
    /**
     * All files with data, without the lock.
     */
    static final List<String> FILES = List.of(SERVERS, BACKUPS, SETTINGS, CONFIGURATION);

    /**
     * @param language      language tag, for example {@code en}
     * @param shortcuts     changed keyboard shortcuts by menu item
     * @param checkReleases whether to look for a newer version of the application at the start
     * @param theme         the look of the application. One from a newer version counts as not chosen
     * @param wrapLines     whether long lines in the console continue on the next row
     * @param showPlayers   whether the list of players next to the console is open
     * @param showServers   whether the list of servers is open, and not only a narrow bar
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Settings(
            String language,
            Map<String, String> shortcuts,
            Boolean checkReleases,
            @JsonFormat(with = JsonFormat.Feature.READ_UNKNOWN_ENUM_VALUES_AS_NULL) Theme theme,
            Boolean wrapLines,
            Boolean showPlayers,
            Boolean showServers
    ) {

        public Settings {
            // Files from older versions do not contain all values.
            shortcuts = shortcuts == null ? Map.of() : Map.copyOf(shortcuts);
            checkReleases = checkReleases == null || checkReleases;
            theme = theme == null ? Theme.DARK : theme;
            wrapLines = wrapLines == null || wrapLines;
            showPlayers = showPlayers == null || showPlayers;
            showServers = showServers == null || showServers;
        }

        public Settings withLanguage(String language) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }

        public Settings withShortcuts(Map<String, String> shortcuts) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }

        public Settings withCheckReleases(boolean checkReleases) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }

        public Settings withTheme(Theme theme) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }

        public Settings withWrapLines(boolean wrapLines) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }

        public Settings withShowPlayers(boolean showPlayers) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }

        public Settings withShowServers(boolean showServers) {
            return new Settings(language, shortcuts, checkReleases, theme, wrapLines, showPlayers, showServers);
        }
    }

    /**
     * The servers, the settings of their backups, and the lock.
     */
    private final Path directory;
    /**
     * Where new servers are created unless the user chooses another place.
     */
    @Getter
    private final Path serversDirectory;
    /**
     * The folder of the portable version, or null if the application is installed.
     */
    private final Path portableRoot;
    /**
     * The folder of version 1.2.0 and earlier, or null for the portable version, which has not changed.
     */
    private final Path oldDirectory;
    /**
     * Where the application is installed, or null for the portable version and for builds that are not installed.
     */
    private final Path installation;
    /**
     * Where the settings are saved. {@link #moveFiles} chooses it.
     */
    private Path settingsDirectory;
    /**
     * Null if the data is not reserved.
     */
    private DataLock lock;

    /**
     * The storage for this copy of the application: its own folder if it is portable, or the home folder.
     */
    public static AppStorage create() {
        String root = System.getProperty(PORTABLE_PROPERTY);
        if (root != null) {
            return portable(Path.of(root));
        }
        Path installation = Optional.ofNullable(System.getProperty(LAUNCHER_PROPERTY))
                .map(launcher -> Path.of(launcher).toAbsolutePath().getParent())
                // On Linux, the launcher is in the folder "bin".
                .map(folder -> HostSystem.isWindows() ? folder : folder.getParent())
                .orElse(null);
        return installed(Path.of(System.getProperty("user.home")), installation);
    }

    /**
     * For a build that is not installed, so all files are in the home folder.
     */
    public static AppStorage inHome(Path home) {
        return installed(home, null);
    }

    /**
     * @param installation the installation folder, or null if there is none
     */
    static AppStorage installed(Path home, Path installation) {
        Path data = home.resolve("Spawnkeeper");
        return new AppStorage(data, data, null, home.resolve(".spawnkeeper"), installation, data, null);
    }

    public static AppStorage portable(Path folder) {
        Path root = folder.toAbsolutePath().normalize();
        Path data = root.resolve("data");
        return new AppStorage(data, root.resolve("servers"), root, null, null, data, null);
    }

    /**
     * Where {@link LogSystem} writes its files. This creates the folder, so call it while the data is reserved.
     *
     * @throws IOException if there is no folder that belongs only to the log
     */
    public Path logDirectory() throws IOException {
        return LogFolder.prepare(directory, this::hasServer);
    }

    /**
     * Whether the folder is the one of a server in the list, or contains it. The server can be missing at the moment,
     * for example because the user has moved it.
     */
    private boolean hasServer(Path folder) {
        try {
            return loadServers().stream()
                    .map(server -> Path.of(server.directory()).toAbsolutePath().normalize())
                    .anyMatch(server -> server.startsWith(folder.toAbsolutePath().normalize())
                            || DataMove.isSame(server, folder));
        } catch (IOException | RuntimeException e) {
            // The start reports the damaged list later, and needs the log for that. Existing files are safe anyway,
            // because the log only gets a folder that was empty.
            return false;
        }
    }

    /**
     * Whether Spawnkeeper keeps data in a file with this name. Windows does not distinguish upper and lower case.
     */
    static boolean isDataFile(String name) {
        return Stream.concat(FILES.stream(), Stream.of(DataLock.FILE, LogFolder.MARK))
                .anyMatch(name::equalsIgnoreCase);
    }

    /**
     * Whether a server in this folder would be in the way of Spawnkeeper's own files. This is the data folder itself,
     * and the names in it that Spawnkeeper uses. This reads the file system.
     */
    public boolean isReserved(Path folder) {
        Path real = Try.of(folder::toRealPath)
                .recover(IOException.class, e -> folder.toAbsolutePath().normalize())
                .get();
        if (DataMove.isSame(real, directory)) {
            return true;
        }
        if (real.getParent() == null || !DataMove.isSame(real.getParent(), directory)) {
            return false;
        }
        String name = real.getFileName().toString();
        return isDataFile(name) || LogFolder.isName(name);
    }

    /**
     * The technical settings of the user. The file does not exist unless the user creates it.
     */
    public Path configurationFile() {
        return settingsFile(CONFIGURATION);
    }

    /**
     * The file that has the current settings, also before {@link #moveFiles} or if that failed.
     */
    private Path settingsFile(String name) {
        return DataMove.find(name, directory, installation, oldDirectory).orElse(settingsDirectory.resolve(name));
    }

    /**
     * Folders that hold more than one server. Neither they nor the folders around them can be deleted as a server.
     */
    public List<Path> protectedFolders() {
        Path home = portableRoot == null ? directory.getParent() : Path.of(System.getProperty("user.home"));
        return Stream.of(
                        directory, serversDirectory, portableRoot, oldDirectory, installation, home,
                        home.resolve("Desktop"), home.resolve("Documents"), home.resolve("Downloads")
                )
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Fails if the portable version is in a folder where it cannot save anything, or if a folder has the name of a data
     * file, for example a server from an older version.
     */
    public void checkWritable() throws UserException {
        Optional<Path> blocked = Stream.concat(FILES.stream(), Stream.of(DataLock.FILE))
                .map(directory::resolve)
                .filter(Files::isDirectory)
                .findFirst();
        if (blocked.isPresent()) {
            throw new UserException("error.data.blocked", blocked.get());
        }
        if (portableRoot == null) {
            return;
        }
        try {
            Files.createDirectories(directory);
            DataMove.checkWritable(directory);
        } catch (IOException e) {
            throw new UserException("error.portable.read-only", portableRoot);
        }
    }

    /**
     * Reserves the data for this copy of the application until {@link #unlock} or the end of its process. Call it
     * before reading any data or opening the log files.
     *
     * <p>The lock file itself stays: if it were deleted, two copies could lock different files with the same name.
     *
     * @throws UserException if another copy uses the data, or if the lock file cannot be created
     */
    public void lock() throws UserException {
        if (lock != null) {
            throw new IllegalStateException("The data is already reserved");
        }
        lock = DataLock.take(directory);
    }

    /**
     * Lets another copy use the data, after a start that failed. Does nothing if the data is not reserved.
     */
    public void unlock() {
        if (lock != null) {
            lock.close();
            lock = null;
        }
    }

    /**
     * Brings the files of an older version to the current places, deletes its log files, and chooses the place of the
     * settings. Call it while the data is reserved, and before anything is loaded.
     *
     * @return notes for the log
     * @throws UserException if a file cannot be moved. Nothing may be loaded then, because the list would be empty
     */
    public List<String> moveFiles() throws UserException {
        if (oldDirectory == null) {
            return LogFolder.deleteOldFiles(directory);
        }
        DataMove move = new DataMove(oldDirectory, directory, installation, SafeFiles.ATOMIC);
        settingsDirectory = move.run();
        return move.notes();
    }

    public List<ServerProfile> loadServers() throws IOException {
        Path file = directory.resolve(SERVERS);
        if (!DataMove.exists(file)) {
            return List.of();
        }
        List<ServerProfile> servers = MAPPER.readValue(
                file.toFile(), new TypeReference<>() {
                }
        );
        return portableRoot == null ? servers : servers.stream()
                .map(server -> withPaths(server, this::fromPortable))
                .toList();
    }

    public void saveServers(List<ServerProfile> servers) throws IOException {
        write(
                directory.resolve(SERVERS), portableRoot == null ? servers : servers.stream()
                        .map(server -> withPaths(server, this::toPortable))
                        .toList()
        );
    }

    /**
     * Returns the settings of the automatic backups by server ID. Servers without an entry have none.
     */
    public Map<String, BackupSchedule> loadBackupSchedules() throws IOException {
        Path file = directory.resolve(BACKUPS);
        return DataMove.exists(file) ? MAPPER.readValue(
                file.toFile(), new TypeReference<>() {
                }
        ) : Map.of();
    }

    public void saveBackupSchedules(Map<String, BackupSchedule> schedules) throws IOException {
        write(directory.resolve(BACKUPS), schedules);
    }

    private static ServerProfile withPaths(ServerProfile server, UnaryOperator<String> change) {
        // An empty Java path means the default Java.
        String java = server.javaPath().isEmpty() ? "" : change.apply(server.javaPath());
        return server.withPaths(change.apply(server.directory()), java);
    }

    private String toPortable(String path) {
        Path absolute = Path.of(path).toAbsolutePath().normalize();
        return absolute.startsWith(portableRoot)
                ? portableRoot.relativize(absolute).toString().replace(File.separatorChar, '/')
                : absolute.toString();
    }

    private String fromPortable(String path) {
        return portableRoot.resolve(path).normalize().toString();
    }

    public Settings loadSettings() throws IOException {
        Path file = settingsFile(SETTINGS);
        return DataMove.exists(file)
                ? MAPPER.readValue(file.toFile(), Settings.class)
                : new Settings(Locale.getDefault().toLanguageTag(), Map.of(), true, Theme.DARK, true, true, true);
    }

    public void saveSettings(Settings settings) throws IOException {
        write(settingsDirectory.resolve(SETTINGS), settings);
    }

    private static void write(Path file, Object value) throws IOException {
        SafeFiles.write(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(value));
    }
}
