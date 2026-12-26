package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.download.Release;
import io.github.justedlev.spawnkeeper.download.ReleaseCheck;
import io.github.justedlev.spawnkeeper.update.AppUpdater;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * Looks for a newer version once per start, if the user allows it. It outlives the window, so changing the language
 * does not repeat the check. Use it only on the JavaFX thread.
 */
public final class ReleaseNotice {

    private final ReleaseCheck check;
    /**
     * Null if this copy cannot replace itself.
     */
    private final AppUpdater updater;
    /**
     * Null for a development build.
     */
    private final String version;
    private final Background background;
    private final Consumer<Boolean> save;
    private final ReadOnlyObjectWrapper<Release> release = new ReadOnlyObjectWrapper<>();
    private boolean enabled;
    private boolean started;
    private Release found;

    /**
     * @param updater installs newer versions, or null if this copy cannot replace itself
     * @param version the version of this copy, or null for a development build
     * @param save    saves the choice of the user
     */
    public ReleaseNotice(
            ReleaseCheck check, AppUpdater updater, String version, Background background, boolean enabled,
            Consumer<Boolean> save
    ) {
        this.check = check;
        this.updater = updater;
        this.version = version;
        this.background = background;
        this.enabled = enabled;
        this.save = save;
    }

    /**
     * The version of this build, or null: only the packaged jar file knows it.
     */
    public static String currentVersion() {
        return ReleaseNotice.class.getPackage().getImplementationVersion();
    }

    /**
     * The newer version to tell the user about, or null.
     */
    ReadOnlyObjectProperty<Release> release() {
        return release.getReadOnlyProperty();
    }

    String version() {
        return version;
    }

    /**
     * Installs the newer version. Returns nothing if the user has to do this: this copy cannot replace itself, or the
     * release does not contain the right file yet.
     */
    Optional<AppUpdater> updater() {
        return Optional.ofNullable(updater)
                .filter(current -> release.get() != null && current.fileOf(release.get()).isPresent());
    }

    boolean isEnabled() {
        return enabled;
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
                () -> check.newerThan(version), newest -> {
                    found = newest.orElse(null);
                    update();
                }, error -> {
                    // Being offline is normal, and the check is not important enough to interrupt the user.
                }
        );
    }

    private void update() {
        release.set(enabled ? found : null);
    }
}
