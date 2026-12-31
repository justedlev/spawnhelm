package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.update.PreparedUpdate;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/**
 * Leads the user through an update of Spawnhelm: what is new, the download, the installation, and the restart. Each of
 * them needs a confirmation, and Spawnhelm never closes while a server is running or other work has not finished.
 */
@RequiredArgsConstructor
final class UpdateSteps {

    private final UiContext context;
    private final BooleanSupplier busy;
    private final Runnable end;

    void run(Release release) {
        if (busy.getAsBoolean()) {
            // Before the download, because the servers cannot be stopped while the next windows are open.
            context.dialogs().info(context.texts().get("update.busy"));
            return;
        }
        context.updater().find(release)
                .flatMap(file -> new UpdateDialog(context, release, file).showAndWait())
                .ifPresent(update -> install(release, update));
    }

    void install(Release release, PreparedUpdate update) {
        InstallUpdateDialog dialog = new InstallUpdateDialog(context, release, update, busy);
        boolean begun = dialog.showAndWait().orElse(false);
        if (begun && !dialog.canceled() && !busy.getAsBoolean()) {
            finish(update);
            return;
        }
        discard(update);
        if (update.isInstalled()) {
            context.dialogs().info(context.texts().get("update.installed", release.version()));
        } else if (begun && !dialog.canceled()) {
            context.dialogs().info(context.texts().get("update.busy"));
        }
    }

    private void finish(PreparedUpdate update) {
        try {
            update.finish();
        } catch (IOException e) {
            discard(update);
            context.dialogs().error(e);
            return;
        }
        end.run();
    }

    private void discard(PreparedUpdate update) {
        context.background().run(
                () -> {
                    update.discard();
                    return null;
                },
                done -> {
                },
                context.dialogs()::error
        );
    }
}
