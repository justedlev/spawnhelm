package io.github.justedlev.spawnhelm.files;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.RollingPolicyBase;
import ch.qos.logback.core.rolling.RolloverFailure;
import ch.qos.logback.core.rolling.TriggeringPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * Compresses each full log file into an archive, such as {@code spawnhelm-2026-01-15-1.log.gz}, and deletes the oldest
 * archives. The name has the day on which the file was full, and a number that starts at 1 each day.
 *
 * <p>The policies of Logback do not fit here. If the process ends at the wrong moment, they can replace a full file
 * that is not compressed yet. They also miss archives that are much older than the limit, and use some characters of
 * the path for their own purposes.
 */
@Slf4j
@RequiredArgsConstructor
final class LogArchives extends RollingPolicyBase implements TriggeringPolicy<ILoggingEvent> {

    private static final String PREFIX = "spawnhelm-";
    private static final String SUFFIX = ".gz";
    /**
     * Only names that this class creates. Anything else belongs to the user.
     */
    private static final Pattern NAME = Pattern.compile(
            PREFIX + "(\\d{4}-\\d\\d-\\d\\d)-([1-9]\\d{0,8})\\.log(\\.gz)?"
    );
    /**
     * Also unfinished archives. Windows does not distinguish upper and lower case.
     */
    private static final Pattern RESERVED = Pattern.compile(
            PREFIX + "\\d{4}-\\d\\d-\\d\\d-\\d+\\.log(\\..*)?",
            Pattern.CASE_INSENSITIVE
    );

    private final Path directory;
    private final int maxFileSize;
    private final int historyDays;
    private final long totalSize;
    /**
     * A single thread, so that two runs never work on the same files. It does not keep the application open: the next
     * start finishes what is left.
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("log-archives").daemon().factory()
    );

    /**
     * @param compressed false for a full file that is not an archive yet
     */
    private record Entry(Path path, LocalDate day, int number, boolean compressed) {
    }

    /**
     * Whether the current log file cannot have this name, because it could be compressed or deleted as an older one.
     */
    static boolean isReserved(String name) {
        return RESERVED.matcher(name).matches();
    }

    @Override
    public String getActiveFileName() {
        return getParentsRawFileProperty();
    }

    @Override
    public boolean isTriggeringEvent(File current, ILoggingEvent event) {
        return current.length() >= maxFileSize;
    }

    /**
     * Moves the current file away. {@link RollingFileAppender} has closed it, and continues with it if this fails.
     */
    @Override
    public void rollover() {
        try {
            Files.move(Path.of(getActiveFileName()), nextFile(LocalDate.now()));
        } catch (IOException e) {
            throw new RolloverFailure("The full log file cannot be moved", e);
        }
        tidyInBackground();
    }

    private Path nextFile(LocalDate day) throws IOException {
        int number = 1 + entries().stream()
                .filter(entry -> entry.day().equals(day))
                .mapToInt(Entry::number)
                .max()
                .orElse(0);
        Path file = file(day, number);
        // The list can miss a file that is being compressed right now. It is only deleted when its archive exists, so
        // the order of these checks matters.
        while (exists(file) || exists(archive(file))) {
            number++;
            file = file(day, number);
        }
        return file;
    }

    private static boolean exists(Path file) {
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS);
    }

    private Path file(LocalDate day, int number) {
        return directory.resolve(PREFIX + day + "-" + number + ".log");
    }

    private static Path archive(Path file) {
        return file.resolveSibling(file.getFileName() + SUFFIX);
    }

    /**
     * Compresses the full files, also those that an earlier process left, and deletes what exceeds the limits.
     */
    void tidyInBackground() {
        worker.execute(() -> {
            try {
                for (Entry entry : files()) {
                    if (!entry.compressed()) {
                        compress(entry.path());
                    }
                }
                deleteOldest();
            } catch (IOException | RuntimeException e) {
                LOG.warn("The log archives cannot be read", e);
            }
        });
    }

    /**
     * Waits for the archives, because afterwards another copy of the application can use the folder.
     */
    @Override
    public void stop() {
        super.stop();
        worker.close();
    }

    private static void compress(Path file) {
        Path archive = archive(file);
        Path temporary = archive.resolveSibling(archive.getFileName() + ".tmp");
        try {
            try (
                    FileChannel channel = FileChannel.open(
                            temporary,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE
                    );
                    GZIPOutputStream output = new GZIPOutputStream(Channels.newOutputStream(channel))
            ) {
                Files.copy(file, output);
                output.finish();
                // The file is deleted below, so its content must have reached the disk.
                channel.force(true);
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(temporary);
                throw e;
            }
            Files.move(temporary, archive, StandardCopyOption.ATOMIC_MOVE);
            Files.delete(file);
        } catch (IOException | RuntimeException e) {
            LOG.warn("A full log file cannot be compressed", e);
        }
    }

    /**
     * The newest file always stays within the limit of the size. Otherwise a large file would be deleted at once.
     */
    private void deleteOldest() throws IOException {
        LocalDate oldestDay = LocalDate.now().minusDays(historyDays);
        List<Entry> newestFirst = files();
        long size = 0;
        for (Entry entry : newestFirst) {
            try {
                size += Files.size(entry.path());
                boolean tooLarge = size > totalSize && entry != newestFirst.getFirst();
                if (tooLarge || entry.day().isBefore(oldestDay)) {
                    Files.delete(entry.path());
                }
            } catch (IOException e) {
                LOG.warn("A log archive cannot be deleted", e);
            }
        }
    }

    /**
     * The archives and the full files that are not compressed yet, from the newest to the oldest. An archive only gets
     * its name when it is complete. A text file next to it was extracted by the user, who may have changed it.
     */
    private List<Entry> files() throws IOException {
        return entries().stream()
                .filter(entry -> Files.isRegularFile(entry.path(), LinkOption.NOFOLLOW_LINKS))
                .filter(entry -> entry.compressed() || Files.notExists(archive(entry.path())))
                .sorted(Comparator.comparing(Entry::day).thenComparing(Entry::number).reversed())
                .toList();
    }

    private List<Entry> entries() throws IOException {
        try (Stream<Path> list = Files.list(directory)) {
            return list.map(LogArchives::entry).flatMap(Optional::stream).toList();
        }
    }

    private static Optional<Entry> entry(Path path) {
        Matcher name = NAME.matcher(path.getFileName().toString());
        if (!name.matches()) {
            return Optional.empty();
        }
        try {
            LocalDate day = LocalDate.parse(name.group(1));
            return Optional.of(new Entry(path, day, Integer.parseInt(name.group(2)), name.group(3) != null));
        } catch (DateTimeException e) {
            // Such a day does not exist, so this class did not create the file.
            return Optional.empty();
        }
    }
}
