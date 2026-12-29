package io.github.justedlev.spawnhelm.files;

/**
 * Technical settings of the log files.
 *
 * @param fileName    the current log file, see {@link LogFileName}
 * @param fileSize    in bytes, before the current log file is compressed into an archive
 * @param historyDays how many days the archives are kept
 * @param totalSize   how many bytes all archives can have together
 * @param level       the lowest level that is written to the log file
 */
public record LogSettings(
        String fileName,
        int fileSize,
        int historyDays,
        long totalSize,
        Level level
) {

    /**
     * The levels of the log file. Logback has levels with the same names.
     */
    public enum Level {
        ERROR, WARN, INFO, DEBUG
    }
}
