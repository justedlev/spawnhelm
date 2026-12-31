package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.update.PreparedUpdate;
import lombok.AccessLevel;
import lombok.Getter;

import java.util.function.BooleanSupplier;

/**
 * Asks before a downloaded version is installed, and does everything that is possible before Spawnhelm closes. The
 * result is true if everything is ready, but the user may have canceled it too late, see {@link #canceled}.
 */
final class InstallUpdateDialog extends TransferDialog<Boolean> {

    private final PreparedUpdate update;
    private final BooleanSupplier busy;
    @Getter(AccessLevel.PACKAGE)
    private boolean canceled;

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
    void interrupt() {
        canceled = true;
        update.cancel();
    }

    @Override
    String cancelingMessage() {
        return texts.get("update.canceling");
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
