package io.github.justedlev.spawnkeeper.files;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.rolling.helper.ArchiveRemover;

import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * Deletes old archives of the log as Logback does, but never twice at the same time.
 *
 * <p>With {@code maxHistory}, Logback 1.6.10 does not wait for the deletion. All deletions, and the search for the end
 * of the day, share a calendar that is not thread-safe. If they overlap, for example because a new day begins with the
 * start of the application, Logback can calculate a wrong day and delete archives that must stay.
 * {@code LogSystemTest.endOfProcessLosesNoMessages} fails without this class.
 */
public final class LogRollingPolicy extends SizeAndTimeBasedRollingPolicy<ILoggingEvent> {

    private int historyDays;
    private long archivesSize;

    /**
     * Logback calls this for {@code <historyDays>}. It is not {@code maxHistory}, which starts the deletion of Logback.
     */
    public void setHistoryDays(int historyDays) {
        this.historyDays = historyDays;
    }

    /**
     * Logback calls this for {@code <archivesSize>}, in bytes.
     */
    public void setArchivesSize(long archivesSize) {
        this.archivesSize = archivesSize;
    }

    @Override
    public void start() {
        super.start();
        // Many users close the application before a file is full or the day ends.
        if (isStarted()) {
            ArchiveRemover remover = getTimeBasedFileNamingAndTriggeringPolicy().getArchiveRemover();
            remover.setMaxHistory(historyDays);
            remover.setTotalSizeCap(archivesSize);
            deleteOldArchives();
        }
    }

    /**
     * Logback calls this while it holds a lock, so nothing else uses the calendar.
     */
    @Override
    public void rollover() {
        super.rollover();
        deleteOldArchives();
    }

    private void deleteOldArchives() {
        Future<?> deletion = getTimeBasedFileNamingAndTriggeringPolicy()
                .getArchiveRemover()
                .cleanAsynchronously(Instant.now());
        boolean interrupted = false;
        boolean running = true;
        while (running) {
            try {
                deletion.get();
                running = false;
            } catch (InterruptedException e) {
                // A canceled download can log too. The deletion would continue without this thread.
                interrupted = true;
            } catch (ExecutionException e) {
                addWarn("The old archives were not deleted", e);
                running = false;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
