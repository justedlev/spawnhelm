package io.github.justedlev.spawnhelm.files;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.model.Theme;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Saves the application data as JSON files in one directory.
 *
 * <p>The portable version keeps everything in its own folder. Paths inside that folder are saved relative to it, so
 * they stay correct when the folder is moved.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class AppStorage {

    /**
     * Channels that were refused because this process already has the lock. On Linux, closing one of them would release
     * that lock, and unreachable channels are closed too.
     */
    private static final Queue<FileChannel> REFUSED = new ConcurrentLinkedQueue<>();

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * Set by {@code packaging/build-installer.sh} to the application folder, only in the portable version.
     */
    private static final String PORTABLE_PROPERTY = "spawnhelm.portable";
    static final String SERVERS = "servers.json";
    /**
     * Separate from the servers, so that an older version, which does not know these settings, keeps them.
     */
    private static final String BACKUPS = "backups.json";
    private static final String SETTINGS = "settings.json";
    private static final String LOCK = "spawnhelm.lock";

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
    private final Locking locking;
    /**
     * Holds the lock, or null if there is none. An unreachable channel is closed and loses its lock.
     */
    private FileChannel lockChannel;
    /**
     * Why the drive cannot lock the data, or null. The data is used without a lock then.
     */
    @Getter
    private IOException lockProblem;

    /**
     * How a file is locked, so that tests can act like a drive that does not support it.
     */
    @FunctionalInterface
    interface Locking {

        /**
         * Returns null if another process has the lock.
         */
        FileLock tryLock(FileChannel channel) throws IOException;
    }

    /**
     * The storage for this copy of the application: its own folder if it is portable, or the home folder.
     */
    public static AppStorage create() {
        String root = System.getProperty(PORTABLE_PROPERTY);
        return root == null ? inHome(Path.of(System.getProperty("user.home"))) : portable(Path.of(root));
    }

    public static AppStorage inHome(Path home) {
        return inHome(home, FileChannel::tryLock);
    }

    static AppStorage inHome(Path home, Locking locking) {
        // The shared run configuration uses a relative home folder, but the paths of servers must be absolute.
        Path absolute = home.toAbsolutePath().normalize();
        return new AppStorage(absolute.resolve(".spawnhelm"), absolute.resolve("Spawnhelm"), null, locking);
    }

    public static AppStorage portable(Path folder) {
        Path root = folder.toAbsolutePath().normalize();
        return new AppStorage(root.resolve("data"), root.resolve("servers"), root, FileChannel::tryLock);
    }

    /**
     * Takes over the data folder of Spawnkeeper, as the application was called up to version 1.2.0. Call it before all
     * other methods, because they use or create the new data folder.
     *
     * @throws UserException if this is not possible. Do not create the data folder then, or the next start could not
     *                       repeat the move
     */
    public void moveOldFolder() throws UserException {
        if (portableRoot == null) {
            OldData.moveFolder(directory.resolveSibling(OldData.DIRECTORY), directory);
        }
    }

    /**
     * Gives the technical settings of Spawnkeeper their new name. Call it after {@link #lock}, because another copy may
     * be using the folder.
     */
    public void renameConfiguration() throws UserException {
        OldData.renameConfiguration(directory);
    }

    /**
     * Where {@link LogSystem} writes its files.
     */
    public Path logDirectory() {
        return directory;
    }

    /**
     * Whether this version or an older one keeps something in a file with this name in the data folder. Windows does
     * not distinguish upper and lower case.
     */
    static boolean isDataFile(String name) {
        return Stream.of(SERVERS, BACKUPS, SETTINGS, LOCK, Configuration.FILE).anyMatch(name::equalsIgnoreCase)
                || OldData.isFile(name);
    }

    /**
     * Where the user can change the technical settings. The file does not exist unless the user creates it.
     */
    public Path configurationFile() {
        return directory.resolve(Configuration.FILE);
    }

    /**
     * Folders that hold more than one server. Neither they nor the folders around them can be deleted as a server.
     */
    public List<Path> protectedFolders() {
        Path home = portableRoot == null ? directory.getParent() : Path.of(System.getProperty("user.home"));
        return List.of(
                directory, serversDirectory, portableRoot == null ? home : portableRoot, home,
                // Servers that were created with Spawnkeeper stay there.
                home.resolve(OldData.SERVERS_DIRECTORY),
                home.resolve("Desktop"), home.resolve("Documents"), home.resolve("Downloads")
        );
    }

    /**
     * Fails if the portable version is in a folder where it cannot save anything.
     */
    public void checkWritable() throws UserException {
        if (portableRoot == null) {
            return;
        }
        try {
            Files.createDirectories(directory);
            // Files.isWritable is not reliable for folders on Windows.
            Files.delete(Files.createTempFile(directory, "check", ".tmp"));
        } catch (IOException e) {
            throw new UserException("error.portable.read-only", portableRoot);
        }
    }

    /**
     * Reserves the data for this copy of the application until {@link #unlock} or the end of its process. Call it
     * before reading or changing any data, and before opening the log files.
     *
     * <p>The operating system releases the lock, also after a crash. The file itself stays: if it were deleted, two
     * copies could lock different files with the same name.
     *
     * <p>Some network drives do not support locks. Refusing to start there would lock users out of their servers, so
     * the data is used without one, and {@link #lockProblem} is not null.
     *
     * @throws UserException if another copy uses the data, or if the lock file cannot be created
     */
    public void lock() throws UserException {
        FileChannel channel;
        try {
            Files.createDirectories(directory);
            channel = FileChannel.open(directory.resolve(LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new UserException("error.data.read-only", directory);
        }
        boolean locked;
        try {
            locked = locking.tryLock(channel) != null;
        } catch (OverlappingFileLockException e) {
            REFUSED.add(channel);
            throw new UserException("error.already-open", directory);
        } catch (IOException e) {
            close(channel);
            lockProblem = e;
            return;
        }
        if (!locked) {
            close(channel);
            throw new UserException("error.already-open", directory);
        }
        lockChannel = channel;
    }

    /**
     * Lets another copy use the data, after a start that failed. Does nothing if the data is not reserved.
     */
    public void unlock() {
        if (lockChannel != null) {
            close(lockChannel);
            lockChannel = null;
        }
    }

    private static void close(FileChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            // Nothing was written, and the lock ends with the process at the latest.
            LOG.warn("The lock file was not closed", e);
        }
    }

    public List<ServerProfile> loadServers() throws IOException {
        Path file = directory.resolve(SERVERS);
        if (!Files.exists(file)) {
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
                SERVERS, portableRoot == null ? servers : servers.stream()
                        .map(server -> withPaths(server, this::toPortable))
                        .toList()
        );
    }

    /**
     * Returns the settings of the automatic backups by server ID. Servers without an entry have none.
     */
    public Map<String, BackupSchedule> loadBackupSchedules() throws IOException {
        Path file = directory.resolve(BACKUPS);
        return Files.exists(file) ? MAPPER.readValue(
                file.toFile(), new TypeReference<>() {
                }
        ) : Map.of();
    }

    public void saveBackupSchedules(Map<String, BackupSchedule> schedules) throws IOException {
        write(BACKUPS, schedules);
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
        Path file = directory.resolve(SETTINGS);
        return Files.exists(file)
                ? MAPPER.readValue(file.toFile(), Settings.class)
                : new Settings(Locale.getDefault().toLanguageTag(), Map.of(), true, Theme.DARK, true, true, true);
    }

    public void saveSettings(Settings settings) throws IOException {
        write(SETTINGS, settings);
    }

    private void write(String name, Object value) throws IOException {
        SafeFiles.write(
                directory.resolve(name),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(value)
        );
    }
}
