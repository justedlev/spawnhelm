package io.github.justedlev.spawnhelm.files;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import lombok.RequiredArgsConstructor;
import lombok.With;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * An exported server in a zip file: first {@value #SETTINGS} with the settings of Spawnhelm, and then the folder of
 * the server as {@value #FILES}.
 *
 * <p>Such a file can come from anybody, so nothing in it is trusted.
 *
 * @param settings what the user has to see before the import. It is not read again, so nothing else is imported.
 * @param entries  the number of entries that a complete archive has
 * @param size     the size of the files, as the archive says. The real one can be different.
 */
public record ServerArchive(Path file, Settings settings, int entries, long size) {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * Increase it if older versions cannot import the new files correctly. Every version must find the number of the
     * format in the same place, to refuse newer files with a clear message.
     */
    static final int FORMAT = 1;
    static final String SETTINGS = "spawnhelm-server.json";
    /**
     * The name in files from version 1.2.0 and earlier, when the application was called Spawnkeeper.
     */
    private static final String OLD_SETTINGS = "spawnkeeper-server.json";
    static final String FILES = "server/";
    private static final String LOGS = "logs";
    private static final int MAX_SETTINGS_SIZE = 1024 * 1024;
    private static final int BUFFER = 64 * 1024;
    /**
     * What stays free on the disk, because running servers could not save their worlds on a full one.
     */
    static final long FREE_RESERVE = 256L * 1024 * 1024;
    /**
     * What even an empty file takes up, so that very many of them cannot fill the disk either.
     */
    static final long ENTRY_SIZE = 4096;

    /**
     * The folders that the user can include.
     */
    public record Parts(boolean backups, boolean logs) {

        private Predicate<Path> skipped(Path folder) {
            return path -> folder.equals(path.getParent())
                    && (!backups && path.endsWith(Backups.DIRECTORY) || !logs && path.endsWith(LOGS));
        }
    }

    /**
     * The settings that are also useful on another computer. The folder and the Java program are missing on purpose:
     * they do not fit there, and their paths often contain the name of the user.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Settings(
            String name,
            String jarName,
            @With int minRamMb,
            @With int maxRamMb,
            String javaArguments,
            String serverArguments,
            boolean serverWindow,
            boolean skipOutdatedWarning,
            boolean autoRestart,
            BackupSchedule backups
    ) {

        public Settings {
            name = name == null ? "" : name.replaceAll("\\p{Cntrl}", " ").strip();
            backups = backups == null ? BackupSchedule.OFF : backups;
        }

        static Settings of(ServerProfile profile, BackupSchedule backups) {
            return new Settings(
                    profile.name(),
                    profile.jarName(),
                    profile.minRamMb(),
                    profile.maxRamMb(),
                    profile.javaArguments(),
                    profile.serverArguments(),
                    profile.serverWindow(),
                    profile.skipOutdatedWarning(),
                    profile.autoRestart(),
                    backups
            );
        }

        /**
         * Lowers the memory if it is more than the given limit, and corrects values that no server can have.
         */
        public Settings withMemoryUpTo(int limitMb) {
            int max = Math.clamp(maxRamMb, ServerProfile.LOWEST_RAM_MB, Math.max(ServerProfile.LOWEST_RAM_MB, limitMb));
            int min = Math.clamp(minRamMb, ServerProfile.LOWEST_RAM_MB, max);
            return withMinRamMb(min).withMaxRamMb(max);
        }

        /**
         * Describes a new server with these settings, which uses the default Java.
         */
        public ServerProfile profile(String newName, Path directory) {
            return new ServerProfile(
                    UUID.randomUUID().toString(),
                    newName,
                    directory.toAbsolutePath().normalize().toString(),
                    jarName,
                    minRamMb,
                    maxRamMb,
                    "",
                    javaArguments,
                    serverArguments,
                    serverWindow,
                    skipOutdatedWarning,
                    autoRestart
            );
        }
    }

    /**
     * Measures the files that an export would contain, before they are compressed. Fails if a link prevents the export.
     */
    public static long measure(Path folder, Parts parts, TransferProgress progress) throws IOException, UserException {
        return check(folder, null, parts, progress);
    }

    /**
     * Exports a server that is not running. Links are followed, as in a backup. An existing file is replaced, but only
     * after the new one is complete.
     */
    public static void write(
            ServerProfile profile,
            BackupSchedule backups,
            Parts parts,
            Path target,
            TransferProgress progress
    ) throws IOException, UserException {
        Path folder = profile.directoryPath();
        if (Files.isDirectory(folder) && !hasServerFile(folder, profile.jarName(), true)) {
            // The import would refuse the file.
            throw new UserException("error.jar.missing", profile.jarPath());
        }
        Path directory = target.toAbsolutePath().getParent();
        long total = Math.max(1, check(folder, directory, parts, progress));
        Path temporary = Files.createTempFile(directory, ".spawnhelm-export-", ".tmp");
        try {
            try (
                    ZipOutputStream zip = new ZipOutputStream(
                            new BufferedOutputStream(Files.newOutputStream(temporary), BUFFER))
            ) {
                zip.putNextEntry(new ZipEntry(SETTINGS));
                zip.write(MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(MAPPER.createObjectNode()
                        .put("format", FORMAT)
                        .set("server", MAPPER.valueToTree(Settings.of(profile, backups)))));
                zip.closeEntry();
                ZipFolders.add(
                        zip,
                        folder,
                        folder,
                        FILES,
                        parts.skipped(folder),
                        new Compression(total, progress)
                );
            }
            progress.accept(1);
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static long check(Path folder, Path archives, Parts parts, TransferProgress progress)
            throws IOException, UserException {
        if (!Files.isDirectory(folder)) {
            throw new UserException("error.folder.missing", folder);
        }
        return ZipFolders.check(
                folder,
                archives,
                parts.skipped(folder),
                "error.export",
                bytes -> progress.accept(0)
        );
    }

    /**
     * Reads the settings from an exported server, and checks everything that can be checked without extracting it.
     */
    public static ServerArchive read(Path file) throws IOException, UserException {
        Settings settings;
        try (
                ZipInputStream zip = new ZipInputStream(
                        new BufferedInputStream(Files.newInputStream(file), BUFFER))
        ) {
            if (!isSettings(zip.getNextEntry())) {
                throw new UserException("error.import.unknown");
            }
            settings = parse(zip.readNBytes(MAX_SETTINGS_SIZE));
        } catch (ZipException | EOFException | IllegalArgumentException e) {
            throw new UserException("error.import.damaged");
        }
        // Wrong arguments and a wrong name must not appear only after everything is extracted.
        settings.withMemoryUpTo(Integer.MAX_VALUE).profile("Server", file.toAbsolutePath().getParent()).validate();
        if (!isFileName(settings.jarName())) {
            throw new UserException("error.import.damaged");
        }
        try (ZipFile zip = new ZipFile(file.toFile())) {
            long size = zip.stream().mapToLong(entry -> Math.max(0, entry.getSize())).sum();
            return new ServerArchive(file, settings, zip.size(), size);
        } catch (ZipException e) {
            throw new UserException("error.import.damaged");
        }
    }

    private static Settings parse(byte[] json) throws IOException, UserException {
        try {
            JsonNode root = MAPPER.readTree(json);
            int format = root.path("format").asInt();
            if (format < 1) {
                throw new UserException("error.import.unknown");
            }
            if (format > FORMAT) {
                throw new UserException("error.import.newer");
            }
            Settings settings = MAPPER.treeToValue(root.path("server"), Settings.class);
            if (settings == null) {
                throw new UserException("error.import.damaged");
            }
            return settings;
        } catch (JsonProcessingException e) {
            throw new UserException("error.import.damaged");
        }
    }

    private static boolean isSettings(ZipEntry entry) {
        return entry != null && List.of(SETTINGS, OLD_SETTINGS).contains(entry.getName());
    }

    /**
     * Extracts the server into an empty folder. If this fails, the caller has to delete what is there.
     */
    public void unpack(Path directory, TransferProgress progress) throws IOException, UserException {
        // Some drives do not tell how much space is free, which is no reason to refuse.
        unpack(directory, StorageUse.free(directory).orElse(Long.MAX_VALUE), progress);
    }

    void unpack(Path directory, long free, TransferProgress progress) throws IOException, UserException {
        Extraction extraction = new Extraction(free, progress);
        extraction.checkSpace(size);
        try (
                SeekableByteChannel channel = Files.newByteChannel(file);
                ZipInputStream zip = new ZipInputStream(
                        new BufferedInputStream(Channels.newInputStream(channel), BUFFER))
        ) {
            extraction.source = channel;
            // Reading stops without an error where the next entry is damaged.
            if (!isSettings(zip.getNextEntry())
                    || 1 + ZipFolders.extract(zip, directory, FILES, extraction) != entries) {
                throw new UserException("error.import.damaged");
            }
        } catch (ZipFolders.UnsafePathException e) {
            throw new UserException("error.import.unsafe");
        } catch (ZipException | EOFException | IllegalArgumentException e) {
            throw new UserException("error.import.damaged");
        }
        if (!hasServerFile(directory, settings.jarName(), false)) {
            throw new UserException("error.import.damaged");
        }
        progress.accept(1);
    }

    /**
     * Whether this is the name of a file and not a path. The import must not start anything outside of its folder.
     */
    private static boolean isFileName(String name) {
        return name != null && !name.isBlank() && !List.of(".", "..").contains(name)
                && name.chars().noneMatch(c -> c == '/' || c == '\\' || Character.isISOControl(c));
    }

    private static boolean hasServerFile(Path directory, String name, boolean followLinks) {
        try {
            return isFileName(name) && (followLinks ? Files.isRegularFile(directory.resolve(name))
                    : Files.isRegularFile(directory.resolve(name), LinkOption.NOFOLLOW_LINKS));
        } catch (InvalidPathException e) {
            // A name from Linux can be impossible on Windows.
            return false;
        }
    }

    /**
     * Keeps the times of the files, because the list of backups is sorted by them.
     */
    @RequiredArgsConstructor
    private static final class Compression implements ZipFolders.Reading {

        private final long total;
        private final TransferProgress progress;
        private long done;

        @Override
        public void read(int bytes) throws IOException {
            done += bytes;
            progress.accept(Math.min(1, (double) done / total));
        }

        @Override
        public void adding(ZipEntry entry, BasicFileAttributes attributes) {
            entry.setLastModifiedTime(attributes.lastModifiedTime());
        }
    }

    /**
     * Counts what is really extracted, because an archive can contain much more than it says.
     */
    @RequiredArgsConstructor
    private static final class Extraction implements ZipFolders.Writing {

        private final long free;
        private final TransferProgress progress;
        private SeekableByteChannel source;
        private long used;

        private void checkSpace(long needed) throws UserException {
            if (needed > free - FREE_RESERVE) {
                throw new UserException("error.import.space", Math.max(0, free) / (1024 * 1024));
            }
        }

        @Override
        public void write(int bytes) throws IOException, UserException {
            used += bytes == 0 ? ENTRY_SIZE : bytes;
            checkSpace(used);
            progress.accept(Math.min(1, (double) source.position() / Math.max(1, source.size())));
        }

        @Override
        public void written(ZipEntry entry, Path file) throws IOException {
            FileTime modified = entry.getLastModifiedTime();
            if (modified != null) {
                Files.setLastModifiedTime(file, modified);
            }
        }
    }
}
