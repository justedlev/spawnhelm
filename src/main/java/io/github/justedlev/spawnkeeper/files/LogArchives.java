package io.github.justedlev.spawnkeeper.files;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * The full log files, compressed as {@code spawnkeeper-<date>-<number>.log.gz}. The number always grows, so it shows
 * the order even if the clock was wrong. The names do not depend on the name of the current file, so the limit still
 * includes all archives after the user changes that name.
 *
 * <p>A full file first gets the ending {@code .uncompressed}, and is only deleted once its archive is complete. If that
 * is interrupted, or the disk is full, the next {@link #tidy} tries again.
 *
 * <p>Only files with exactly these names are changed. A copy or an extracted archive has another name and stays.
 *
 * <p>Do not log here: Log4j calls this while it changes the files, and would wait for itself.
 */
final class LogArchives {

    private static final String PREFIX = "spawnkeeper-";
    private static final String COMPRESSED = ".gz";
    private static final String UNCOMPRESSED = ".uncompressed";
    private static final String BASE = PREFIX + "\\d{4}-\\d\\d-\\d\\d-([1-9]\\d{0,17})\\.log";
    private static final Pattern OWN = Pattern.compile(BASE + "\\.(gz|uncompressed)");
    /**
     * What {@link SafeFiles} leaves behind if the process ends while it writes an archive.
     */
    private static final Pattern UNFINISHED = Pattern.compile("\\." + BASE + "\\.gz\\.[0-9a-f-]{36}\\.tmp");
    /**
     * Also names that only look like an archive. Windows does not distinguish upper and lower case.
     */
    private static final Pattern SIMILAR = Pattern.compile("\\.?" + BASE + "(\\..*)?", Pattern.CASE_INSENSITIVE);

    private final Path directory;
    private final int limit;

    /**
     * @param limit how many full files to keep, also 0
     */
    LogArchives(Path directory, int limit) {
        this.directory = directory;
        this.limit = limit;
    }

    /**
     * Whether an archive, or a file made from one, could have this name.
     */
    static boolean isSimilar(String name) {
        return SIMILAR.matcher(name).matches();
    }

    /**
     * Takes the full log file, which must be closed. It stays uncompressed until {@link #tidy}.
     */
    void add(Path log) throws IOException {
        // Also counts copies and extracted archives, so that two different logs never have the same number.
        long highest = list().stream()
                .filter(file -> isSimilar(name(file)))
                .mapToLong(LogArchives::number)
                .max()
                .orElse(0);
        Path full = directory.resolve(PREFIX + LocalDate.now() + "-" + (highest + 1) + ".log" + UNCOMPRESSED);
        Files.move(log, full, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Deletes the oldest files above the limit and compresses the others. A file that fails does not stop the rest.
     *
     * @throws IOException the first failure. The log it belongs to is still there
     */
    void tidy() throws IOException {
        List<Path> files = list().stream()
                .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                .toList();
        // One number has two files if the process ended before the uncompressed one was deleted.
        Map<Long, List<Path>> newestFirst = files.stream()
                .filter(file -> OWN.matcher(name(file)).matches())
                .collect(Collectors.groupingBy(
                        LogArchives::number, () -> new TreeMap<>(Comparator.reverseOrder()), Collectors.toList()
                ));
        // Deleting comes first, because it makes room on a full disk.
        List<Path> unwanted = Stream.concat(
                files.stream().filter(file -> UNFINISHED.matcher(name(file)).matches()),
                newestFirst.values().stream().skip(limit).flatMap(List::stream)
        ).toList();
        List<Path> uncompressed = newestFirst.values().stream()
                .limit(limit)
                .flatMap(List::stream)
                .filter(file -> name(file).endsWith(UNCOMPRESSED))
                .toList();
        IOException problem = null;
        for (Path file : unwanted) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                problem = first(problem, e);
            }
        }
        for (Path file : uncompressed) {
            try {
                compress(file);
            } catch (IOException e) {
                problem = first(problem, e);
            }
        }
        if (problem != null) {
            throw problem;
        }
    }

    private List<Path> list() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static void compress(Path file) throws IOException {
        String name = name(file);
        // In memory, because the archive is small, and SafeFiles only shows it under its name once it is complete.
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        try (OutputStream output = new GZIPOutputStream(content)) {
            Files.copy(file, output);
        }
        SafeFiles.write(
                file.resolveSibling(name.substring(0, name.length() - UNCOMPRESSED.length()) + COMPRESSED),
                content.toByteArray()
        );
        Files.delete(file);
    }

    private static IOException first(IOException problem, IOException next) {
        if (problem == null) {
            return next;
        }
        problem.addSuppressed(next);
        return problem;
    }

    private static long number(Path file) {
        // Every pattern of this class matches this one too.
        Matcher matcher = SIMILAR.matcher(name(file));
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not an archive");
        }
        return Long.parseLong(matcher.group(1));
    }

    private static String name(Path file) {
        return file.getFileName().toString();
    }
}
