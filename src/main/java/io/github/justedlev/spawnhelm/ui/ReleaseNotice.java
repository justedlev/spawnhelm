package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.download.ReleaseCheck;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import lombok.AccessLevel;
import lombok.Getter;

import java.util.function.Consumer;

/**
 * Looks for a newer version once per start, if the user allows it. It outlives the window, so changing the language
 * does not repeat the check. Use it only on the JavaFX thread.
 */
public final class ReleaseNotice {

    private final ReleaseCheck check;
    private final Background background;
    private final Consumer<Boolean> save;
    private final ReadOnlyObjectWrapper<Release> newRelease = new ReadOnlyObjectWrapper<>();
    @Getter(AccessLevel.PACKAGE)
    private boolean enabled;
    private boolean started;
    private Release found;

    /**
     * @param save saves the choice of the user
     */
    public ReleaseNotice(ReleaseCheck check, Background background, boolean enabled, Consumer<Boolean> save) {
        this.check = check;
        this.background = background;
        this.enabled = enabled;
        this.save = save;
    }

    /**
     * The version of this build, or null: only the packaged jar file knows it.
     */
    static String currentVersion() {
        return ReleaseNotice.class.getPackage().getImplementationVersion();
    }

    /**
     * The newer version to tell the user about, or null.
     */
    ReadOnlyObjectProperty<Release> newRelease() {
        return newRelease.getReadOnlyProperty();
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
        save.accept(enabled);
        update();
        start();
    }

    /**
     * Checks in the background, unless this is turned off or has already been done.
     */
    void start() {
        if (!enabled || started) {
            return;
        }
        started = true;
        background.run(
                () -> check.newerThan(currentVersion()),
                release -> show(release.orElse(null)),
                error -> {
                    // Being offline is normal, and the check is not important enough to interrupt the user.
                }
        );
    }

    /**
     * @param release null if there is none
     */
    void show(Release release) {
        found = release;
        update();
    }

    private void update() {
        newRelease.set(enabled ? found : null);
    }
}
