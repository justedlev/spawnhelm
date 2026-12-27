package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.download.Release;
import io.github.justedlev.spawnkeeper.files.TransferProgress;
import io.github.justedlev.spawnkeeper.update.AppUpdater;
import io.github.justedlev.spawnkeeper.update.PreparedUpdate;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.OptionalLong;

/**
 * Shows what is new in a version, and downloads it if the user wants that. The result is ready to be installed, which
 * the user has to confirm separately.
 */
final class UpdateDialog extends TransferDialog<PreparedUpdate> {

    private final Release release;
    private final AppUpdater updater;
    private final Object interruption = new Object();
    /**
     * The thread that downloads the file, or null. Guarded by {@link #interruption}.
     */
    private Thread interruptible;

    UpdateDialog(UiContext context, Release release, AppUpdater updater, Runnable openRelease) {
        super(
                context, context.texts().get("update.title", release.version()),
                context.texts().get("update.download")
        );
        this.release = release;
        this.updater = updater;
        long size = updater.fileOf(release).map(Release.File::size).orElse(0L);
        Label changes = InstallPlanPane.wrapped(release.changes(), "label");
        changes.setId("updateChanges");
        ScrollPane scroll = new ScrollPane(changes);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(520);
        scroll.setPrefViewportHeight(260);
        scroll.getStyleClass().add("plain-scroll");
        Hyperlink link = new Hyperlink(texts.get("update.release"));
        link.setOnAction(event -> openRelease.run());
        setDetails(
                InstallPlanPane.wrapped(
                        texts.get(
                                "update.text", context.releaseNotice().version(), release.version(),
                                new UsageTexts(texts).size(OptionalLong.of(size))
                        ), "label"
                ),
                InstallPlanPane.wrapped(texts.get("update.changes"), "section"), scroll, link
        );
    }

    @Override
    void begin() {
        run(
                Background.Load.DOWNLOADS, texts.get("update.downloading"), progress -> {
                    synchronized (interruption) {
                        interruptible = Thread.currentThread();
                    }
                    try {
                        // The user may have canceled before the thread could be interrupted.
                        progress.accept(0);
                        return updater.prepare(release, new Steps(progress));
                    } finally {
                        synchronized (interruption) {
                            interruptible = null;
                            // An interruption that came too late must not reach other work.
                            Thread.interrupted();
                        }
                    }
                }
        );
    }

    @Override
    void interrupt() {
        synchronized (interruption) {
            if (interruptible != null) {
                interruptible.interrupt();
            }
        }
    }

    @RequiredArgsConstructor
    private final class Steps implements AppUpdater.Progress {

        private final TransferProgress progress;

        @Override
        public void accept(double share) {
            try {
                progress.accept(share);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void unpacking() {
            showStep(texts.get("update.unpacking"));
        }
    }
}
