package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.update.PreparedUpdate;

import java.util.function.BooleanSupplier;

/**
 * Asks before a downloaded version is installed, and does everything that is possible before Spawnhelm closes. The
 * result is true if Spawnhelm has to close now.
 */
final class InstallUpdateDialog extends TransferDialog<Boolean> {

    private final PreparedUpdate update;
    private final BooleanSupplier busy;

    /**
     * @param busy whether a server is running or other work has not finished
     */
    InstallUpdateDialog(UiContext context, Release release, PreparedUpdate update, BooleanSupplier busy) {
        super(
                context,
                context.texts().get("update.title", release.version()),
                context.texts().get("update.install")
        );
        this.update = update;
        this.busy = busy;
        boolean administrator = context.updater().needsAdministrator();
        setDetails(
                InstallPlanPane.wrapped(texts.get("update.ready", release.version()), "label"),
                InstallPlanPane.wrapped(
                        texts.get(administrator ? "update.administrator" : "update.close"),
                        "notice"
                ),
                UpdateDialog.releaseLink(context, release)
        );
    }

    @Override
    void begin() {
        if (busy.getAsBoolean()) {
            showStatus(texts.get("update.busy"));
            return;
        }
        run(
                texts.get(context.updater().needsAdministrator() ? "update.asking" : "update.preparing"),
                progress -> {
                    update.begin();
                    return true;
                }
        );
    }
}
