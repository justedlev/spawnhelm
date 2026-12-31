package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.update.PreparedUpdate;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;

import java.util.OptionalLong;

/**
 * Shows what is new in a version, and downloads it if the user wants that. The result is the update that is ready to be
 * installed.
 */
final class UpdateDialog extends TransferDialog<PreparedUpdate> {

    private final Release release;
    private final Release.File file;

    UpdateDialog(UiContext context, Release release, Release.File file) {
        super(
                context,
                context.texts().get("update.title", release.version()),
                context.texts().get("update.download")
        );
        this.release = release;
        this.file = file;
        Label heading = new Label(texts.get("update.changes"));
        heading.getStyleClass().add("section");
        TextArea changes = new TextArea(release.changes());
        changes.setId("updateChanges");
        changes.setEditable(false);
        changes.setWrapText(true);
        changes.setPrefSize(520, 220);
        String size = new UsageTexts(texts).size(OptionalLong.of(file.size()));
        setDetails(
                heading,
                changes,
                InstallPlanPane.wrapped(texts.get("update.text", file.name(), size), "label"),
                releaseLink(context, release)
        );
    }

    /**
     * For users who want to install the version themselves.
     */
    static Hyperlink releaseLink(UiContext context, Release release) {
        Hyperlink link = new Hyperlink(context.texts().get("update.page"));
        link.setOnAction(event -> context.openDocument().accept(MainController.releasePage(release.version())));
        return link;
    }

    @Override
    void begin() {
        run(texts.get("update.downloading"), progress -> context.updater().prepare(release, file, progress));
    }
}
