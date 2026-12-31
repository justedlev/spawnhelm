package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.input.KeyEvent;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Future;
import java.util.function.Predicate;

/**
 * The list of mod loaders or builds for the chosen version of Minecraft. It is loaded in the background, and while it
 * does not fit the version, nothing is chosen. All methods belong to the interface thread.
 */
final class BuildChoice {

    /**
     * After a pause of this length, typing begins a new search.
     */
    private static final Duration TYPING_PAUSE = Duration.ofSeconds(1);

    /**
     * How many newer builds are visible above the chosen one when the list opens.
     */
    private static final int ROWS_ABOVE = 3;

    private final UiContext context;
    private final Texts texts;
    private final Runnable onChange;
    private final Label label = new Label();
    private final ComboBox<Build> box = new ComboBox<>();
    private ServerType type = ServerType.VANILLA;
    /**
     * Null if none is chosen.
     */
    private Version version;
    private String preferred = "";
    private boolean unstable;
    private List<Build> builds = List.of();
    /**
     * Compared by identity, so that the answer for an earlier choice is ignored. Null if nothing is loading.
     */
    private Object request;
    private Future<?> work;
    /**
     * Why the list could not be loaded, or null.
     */
    private Throwable error;
    private String typed = "";
    private long typedAt;

    /**
     * @param onChange called when loading begins or ends, or when the version of Minecraft changes
     */
    BuildChoice(UiContext context, Runnable onChange) {
        this.context = context;
        this.texts = context.texts();
        this.onChange = onChange;
        label.setMinWidth(Label.USE_PREF_SIZE);
        box.setId("build");
        box.setMaxWidth(Double.MAX_VALUE);
        box.setConverter(new DisplayConverter<>(this::describe));
        box.setTooltip(new Tooltip(texts.get("create.build.hint")));
        box.addEventHandler(KeyEvent.KEY_TYPED, event -> find(event.getCharacter()));
        box.setOnShown(event -> showChosen());
        label.managedProperty().bind(label.visibleProperty());
        label.visibleProperty().bind(box.visibleProperty());
        box.managedProperty().bind(box.visibleProperty());
        box.setVisible(false);
    }

    Label label() {
        return label;
    }

    ComboBox<Build> box() {
        return box;
    }

    /**
     * Loads the builds for a version, unless they are already there.
     *
     * @param version   null if none is chosen
     * @param preferred the build to choose at first if the service has it, or an empty string for the recommended one
     */
    void show(ServerType type, Version version, String preferred) {
        if (version != null && version.equals(this.version) && error == null) {
            return;
        }
        this.type = type;
        this.version = version;
        this.preferred = preferred;
        Optional<String> name = type.buildName();
        name.map(texts::get).ifPresent(label::setText);
        box.setVisible(name.isPresent());
        load();
    }

    /**
     * Loads the list again after a failure.
     */
    void load() {
        cancel();
        error = null;
        builds = List.of();
        if (version != null && type.buildName().isPresent()) {
            Object current = new Object();
            request = current;
            ServerSource source = type.source(context);
            Version wanted = version;
            work = context.background().run(
                    () -> source.builds(wanted),
                    loaded -> finish(current, loaded, null),
                    failure -> finish(current, List.of(), failure)
            );
        }
        fill();
        onChange.run();
    }

    private void finish(Object finished, List<Build> loaded, Throwable failure) {
        if (request == finished) {
            request = null;
            builds = loaded;
            error = failure;
            fill();
            onChange.run();
        }
    }

    /**
     * Stops loading. Nothing is reported anymore.
     */
    void cancel() {
        request = null;
        if (work != null) {
            work.cancel(true);
        }
    }

    /**
     * Whether to also show builds that are not stable.
     */
    void setUnstable(boolean unstable) {
        this.unstable = unstable;
        fill();
    }

    boolean hasUnstable() {
        return builds.stream().anyMatch(build -> !build.stable());
    }

    boolean isLoading() {
        return request != null;
    }

    Optional<Throwable> error() {
        return Optional.ofNullable(error);
    }

    /**
     * Whether a server can be created with the choice.
     */
    boolean isReady() {
        return version != null && (type.buildName().isEmpty() || box.getValue() != null);
    }

    /**
     * Returns null if the server has no version of its own.
     */
    Build value() {
        return box.getValue();
    }

    private void fill() {
        Build chosen = box.getValue();
        List<Build> shown = builds.stream()
                .filter(build -> unstable || build.stable() || build.recommended() || build.id().equals(preferred))
                .toList();
        box.getItems().setAll(shown);
        box.setDisable(shown.isEmpty());
        box.setValue(first(shown, build -> build.equals(chosen))
                .or(() -> first(shown, build -> build.id().equals(preferred)))
                .or(() -> first(shown, Build::recommended))
                .orElse(null));
    }

    private static Optional<Build> first(List<Build> builds, Predicate<Build> condition) {
        return builds.stream().filter(condition).findFirst();
    }

    private String describe(Build build) {
        if (build.recommended()) {
            return texts.get(
                    build.stable() ? "create.build.recommended" : "create.build.recommended-unstable",
                    build.id()
            );
        }
        return build.stable() ? build.id() : texts.get("client.unstable", build.id());
    }

    /**
     * The list would open at its beginning, even if the chosen build is far below.
     */
    private void showChosen() {
        if (box.getSkin() instanceof ComboBoxListViewSkin<?> skin
                && skin.getPopupContent() instanceof ListView<?> list) {
            list.scrollTo(Math.max(0, box.getSelectionModel().getSelectedIndex() - ROWS_ABOVE));
        }
    }

    /**
     * Some versions have hundreds of builds, so typing the beginning of one chooses it.
     */
    private void find(String character) {
        if (!character.matches("[\\w.+-]")) {
            return;
        }
        long now = System.nanoTime();
        typed = now - typedAt > TYPING_PAUSE.toNanos() ? character : typed + character;
        typedAt = now;
        first(box.getItems(), build -> build.id().startsWith(typed)).ifPresent(box::setValue);
    }
}
