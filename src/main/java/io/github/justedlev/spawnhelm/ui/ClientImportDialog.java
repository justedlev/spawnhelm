package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import io.github.justedlev.spawnhelm.mods.local.ClientFolder;
import io.github.justedlev.spawnhelm.mods.local.ClientScan;
import io.github.justedlev.spawnhelm.mods.local.CopyPlan;
import io.github.justedlev.spawnhelm.mods.local.GameSetup;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.ModFile;
import io.github.justedlev.spawnhelm.server.ClientImport;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.worlds.ClientContent;
import io.github.justedlev.spawnhelm.worlds.ClientWorld;
import io.github.justedlev.spawnhelm.worlds.WorldVersion;
import io.github.palexdev.materialfx.controls.MFXButton;
import io.github.palexdev.materialfx.controls.MFXTextField;
import io.github.palexdev.materialfx.controls.MFXToggleButton;
import io.github.palexdev.materialfx.enums.FloatMode;
import javafx.beans.binding.Bindings;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import lombok.RequiredArgsConstructor;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Creates a server that fits a Minecraft client on this computer: with the same version and mod loader, the mods that
 * the server needs, and a copy of a single-player world.
 */
final class ClientImportDialog extends TransferDialog<ClientImportDialog.Imported> {

    private static final double WIDTH = 640;
    private static final double VALUE_WIDTH = 480;
    /**
     * With all notices in full, the dialog could be higher than the screen.
     */
    private static final double NOTICES_HEIGHT = 160;
    /**
     * More names than this would push the buttons out of the window.
     */
    private static final int MAX_NAMES = 5;
    private static final String SEPARATOR = "  \u2022  ";
    private static final String DEFAULT_NAME = "Survival";
    /**
     * Servers with plugins can keep the dimensions in other places than the client.
     */
    private static final List<ServerType> TYPES = List.of(
            ServerType.VANILLA,
            ServerType.FABRIC,
            ServerType.QUILT,
            ServerType.FORGE,
            ServerType.NEOFORGE
    );

    /**
     * @param javaVersion major Java version the server needs, or 0 if unknown
     * @param undecided   the client folder if it has mods that only the user can decide about, or null
     */
    record Imported(Server server, int javaVersion, Path undecided) {
    }

    /**
     * @param world null for a new world
     */
    private record Choice(ClientWorld world) {
    }

    /**
     * What is known about a type of server.
     *
     * @param versions  the ones that can be downloaded, newest first
     * @param published all versions of Minecraft, newest first
     * @param mods      the mods of the client, or null if there are none or the server cannot load any
     */
    private record Offer(List<Version> versions, List<Version> published, ClientScan mods) {
    }

    private final ComboBox<Path> folder = new ComboBox<>();
    private final ComboBox<Choice> world = new ComboBox<>();
    private final Label details = InstallPlanPane.wrapped("", "muted");
    private final ComboBox<ServerType> type = new ComboBox<>();
    private final ComboBox<Version> version = new ComboBox<>();
    private final BuildChoice builds;
    private final MFXToggleButton unstableBuilds = new MFXToggleButton();
    private final MFXToggleButton copyMods = new MFXToggleButton();
    private final Label modNames = InstallPlanPane.wrapped("", "muted");
    private final MFXTextField name = new MFXTextField(DEFAULT_NAME);
    private final MFXTextField location = new MFXTextField();
    private final VBox notices = new VBox(8);
    private final Object interruption = new Object();
    /**
     * The thread that downloads or installs the server, or null. Guarded by {@link #interruption}.
     */
    private Thread interruptible;
    /**
     * Compared by identity, so that the result of an older request is ignored.
     */
    private Object request;
    private ClientContent content;
    private Offer offer;
    private boolean filling;

    ClientImportDialog(UiContext context) {
        super(context, context.texts().get("client.title"), context.texts().get("client.button"));
        builds = new BuildChoice(context, this::showBuilds);
        location.setText(context.serversDirectory().toString());
        for (MFXTextField field : List.of(name, location)) {
            field.setFloatMode(FloatMode.DISABLED);
            field.setMaxWidth(Double.MAX_VALUE);
        }
        for (ComboBox<?> box : List.of(folder, world, type, version, builds.box())) {
            box.setMaxWidth(Double.MAX_VALUE);
            box.setPrefWidth(VALUE_WIDTH);
        }
        folder.setId("clientFolder");
        world.setId("clientWorld");
        type.setId("clientType");
        version.setId("clientVersion");
        unstableBuilds.setId("clientUnstableBuilds");
        copyMods.setId("clientMods");
        modNames.setId("clientModNames");
        name.setId("clientName");
        location.setId("clientLocation");
        notices.setId("clientNotices");
        type.getItems().setAll(TYPES);
        type.setValue(ServerType.VANILLA);
        type.setConverter(new DisplayConverter<>(item -> texts.get(item.key("create.type"))));
        version.setConverter(new DisplayConverter<>(
                item -> item.stable() ? item.id() : texts.get("client.unstable", item.id())));
        world.setConverter(new DisplayConverter<>(this::describe));
        unstableBuilds.setText(texts.get("create.build.show-unstable"));
        unstableBuilds.setVisible(false);
        copyMods.setText(texts.get("client.mods.copy"));
        copyMods.setSelected(true);
        for (Label label : List.of(details, modNames)) {
            label.setPrefWidth(VALUE_WIDTH);
            hideWhenEmpty(label);
        }
        setDetails(content(), scrolled(notices), wide(texts.get("client.hint"), "muted"));
        folder.valueProperty().addListener((property, old, chosen) -> read(chosen));
        world.valueProperty().addListener((property, old, chosen) -> chooseWorld());
        type.valueProperty().addListener((property, old, chosen) -> load());
        version.valueProperty().addListener((property, old, chosen) -> chooseVersion());
        unstableBuilds.selectedProperty().addListener((property, old, selected) -> builds.setUnstable(selected));
        copyMods.selectedProperty().addListener((property, old, selected) -> describePlan());
        setOnHidden(event -> {
            request = null;
            builds.cancel();
        });
        setPossible(false);
        showStatus(texts.get("client.choose"));
        showContent();
        findClients();
    }

    private static void hideWhenEmpty(Label label) {
        label.visibleProperty().bind(label.textProperty().isNotEmpty());
        label.managedProperty().bind(label.visibleProperty());
    }

    private static Label wide(String text, String style) {
        Label label = InstallPlanPane.wrapped(text, style);
        label.setPrefWidth(WIDTH);
        return label;
    }

    private static Node scrolled(VBox rows) {
        ScrollPane scroll = new ScrollPane(rows) {
            @Override
            protected double computeMinHeight(double width) {
                return Math.min(NOTICES_HEIGHT, Math.ceil(rows.prefHeight(WIDTH)));
            }

            @Override
            protected double computePrefHeight(double width) {
                return computeMinHeight(width);
            }
        };
        scroll.setFitToWidth(true);
        scroll.setPrefWidth(WIDTH);
        scroll.getStyleClass().add("plain-scroll");
        scroll.visibleProperty().bind(Bindings.isNotEmpty(rows.getChildren()));
        scroll.managedProperty().bind(scroll.visibleProperty());
        return scroll;
    }

    private Node content() {
        folder.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(Path path, boolean empty) {
                super.updateItem(path, empty);
                // The end of a long path is what tells the clients apart.
                setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
                setText(empty || path == null ? "" : path.toString());
            }
        });
        copyMods.managedProperty().bind(copyMods.visibleProperty());
        unstableBuilds.managedProperty().bind(unstableBuilds.visibleProperty());
        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.addRow(0, label("mods.folder"), withBrowse(folder, this::chooseClient));
        grid.addRow(1, label("client.world"), world);
        grid.add(details, 1, 2);
        grid.addRow(3, label("create.type"), type);
        grid.addRow(4, label("create.version"), version);
        grid.addRow(5, builds.label(), new VBox(4, builds.box(), unstableBuilds));
        grid.addRow(6, label("client.mods"), new VBox(4, copyMods, modNames));
        grid.addRow(7, label("create.name"), name);
        grid.addRow(8, label("create.location"), withBrowse(location, this::chooseLocation));
        GridPane.setHgrow(name, Priority.ALWAYS);
        return grid;
    }

    private Node withBrowse(Node field, Runnable action) {
        MFXButton browse = new MFXButton(texts.get("action.browse"));
        browse.setMinWidth(MFXButton.USE_PREF_SIZE);
        browse.setOnAction(event -> action.run());
        HBox.setHgrow(field, Priority.ALWAYS);
        return new HBox(8, field, browse);
    }

    private Label label(String key) {
        Label label = new Label(texts.get(key));
        label.setMinWidth(Label.USE_PREF_SIZE);
        return label;
    }

    private Optional<Path> chooseDirectory(String title) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(title);
        return Optional.ofNullable(chooser.showDialog(getDialogPane().getScene().getWindow())).map(File::toPath);
    }

    private void chooseLocation() {
        chooseDirectory(texts.get("create.location")).ifPresent(path -> location.setText(path.toString()));
    }

    private void chooseClient() {
        chooseDirectory(texts.get("mods.folder")).ifPresent(this::useClient);
    }

    void useClient(Path path) {
        if (path.equals(folder.getValue())) {
            read(path);
            return;
        }
        if (!folder.getItems().contains(path)) {
            folder.getItems().add(path);
        }
        folder.setValue(path);
    }

    private void findClients() {
        // Fails only if the home folder is unusable. The user can still choose a folder.
        context.background().run(
                ClientFolder::suggestionsForServer,
                found -> {
                    found.stream().filter(path -> !folder.getItems().contains(path)).forEach(folder.getItems()::add);
                    if (folder.getValue() == null && !found.isEmpty()) {
                        folder.setValue(found.getFirst());
                    }
                },
                error -> {
                }
        );
    }

    /**
     * Reads the client, and then suggests what fits it.
     */
    private void read(Path client) {
        content = null;
        offer = null;
        showContent();
        Object current = begin(texts.get("client.reading"));
        context.background().run(
                () -> ClientContent.of(client),
                result -> {
                    if (request == current) {
                        content = result;
                        showContent();
                        chooseWorld();
                    }
                },
                error -> fail(current, error)
        );
    }

    private Object begin(String message) {
        request = new Object();
        setPossible(false);
        showStatus(message);
        return request;
    }

    private void fail(Object current, Throwable error) {
        if (request == current) {
            request = null;
            showStatus(texts.describe(error));
            // The button repeats the step that failed. Another folder has to be chosen if the client was not read.
            setPossible(content != null);
        }
    }

    private void showContent() {
        filling = true;
        world.getItems().setAll(new Choice(null));
        if (content != null) {
            content.worlds().stream().map(Choice::new).forEach(world.getItems()::add);
        }
        // The world that was played last is the first one after the entry for a new world.
        world.getSelectionModel().select(Math.min(1, world.getItems().size() - 1));
        filling = false;
        showOffer();
    }

    private String describe(Choice choice) {
        ClientWorld item = choice.world();
        if (item == null) {
            return texts.get("client.world.new");
        }
        return String.join(SEPARATOR, item.name(), versionOf(item));
    }

    private String versionOf(ClientWorld item) {
        return item.version() == null ? texts.get("client.version.unknown") : item.version().name();
    }

    /**
     * What tells worlds with the same name apart.
     */
    private String details(ClientWorld item) {
        return Stream.of(
                        Optional.ofNullable(item.lastPlayed())
                                .map(texts::dateAndTime)
                                .map(time -> texts.get("client.played", time)),
                        Optional.ofNullable(item.gameMode()).map(mode -> texts.get("client.mode." + mode)),
                        Optional.of("client.hardcore").filter(key -> item.hardcore()).map(texts::get),
                        Optional.of(texts.get("client.folder", item.folder().getFileName()))
                )
                .flatMap(Optional::stream)
                .collect(Collectors.joining(SEPARATOR));
    }

    private ClientWorld selectedWorld() {
        return Optional.ofNullable(world.getValue()).map(Choice::world).orElse(null);
    }

    private void chooseWorld() {
        if (filling || content == null) {
            return;
        }
        ClientWorld item = selectedWorld();
        name.setText(item == null ? clientName() : item.name());
        Loader loader = item == null ? content.setup().loader() : item.suggestedLoader(content.setup());
        ServerType suggested = TYPES.stream()
                .filter(candidate -> loader(candidate) == loader)
                .findFirst()
                .orElse(ServerType.VANILLA);
        if (suggested != type.getValue()) {
            type.setValue(suggested);
        } else if (offer == null) {
            load();
        } else {
            showOffer();
        }
    }

    /**
     * The folder of a launcher instance has its name, but the one of the official launcher is always the same.
     */
    private String clientName() {
        return Optional.ofNullable(content.folder().getFileName())
                .map(Path::toString)
                .filter(text -> !List.of(".minecraft", "minecraft").contains(text))
                .orElse(DEFAULT_NAME);
    }

    private static Loader loader(ServerType type) {
        return switch (type) {
            case FABRIC -> Loader.FABRIC;
            case QUILT -> Loader.QUILT;
            case FORGE -> Loader.FORGE;
            case NEOFORGE -> Loader.NEOFORGE;
            default -> Loader.NONE;
        };
    }

    /**
     * Loads the versions of the chosen type, and checks which mods it needs.
     */
    private void load() {
        offer = null;
        showOffer();
        if (content == null) {
            return;
        }
        ClientContent client = content;
        ServerType chosen = type.getValue();
        Object current = begin(texts.get("create.loading"));
        context.background().run(
                () -> {
                    List<Version> versions = chosen.source(context).versions();
                    List<Version> published = chosen == ServerType.VANILLA ? versions : context.catalog().versions();
                    ClientScan mods = chosen == ServerType.VANILLA || !client.hasMods()
                            ? null : ClientScan.of(client.folder(), new GameSetup(loader(chosen), ""));
                    return new Offer(versions, published, mods);
                },
                result -> {
                    if (request == current) {
                        offer = result;
                        showStatus("");
                        showOffer();
                    }
                },
                error -> fail(current, error)
        );
    }

    private void showOffer() {
        filling = true;
        List<Version> fitting = offer == null ? List.of() : fitting();
        version.getItems().setAll(fitting);
        version.setValue(suggested(fitting));
        filling = false;
        chooseVersion();
    }

    private void chooseVersion() {
        if (filling) {
            return;
        }
        builds.show(type.getValue(), version.getValue(), clientLoaderVersion());
        describePlan();
    }

    /**
     * Only a suggestion: it is compared with the versions that the service offers.
     */
    private String clientLoaderVersion() {
        return Optional.ofNullable(content)
                .map(ClientContent::setup)
                .filter(setup -> setup.loader() == loader(type.getValue()))
                .map(GameSetup::loaderVersion)
                .orElse("");
    }

    private void showBuilds() {
        unstableBuilds.setVisible(builds.hasUnstable());
        if (offer != null) {
            showStatus(builds.isLoading() ? texts.get("create.build.loading")
                    : builds.error().map(texts::describe).orElse(""));
        }
        updatePossible();
    }

    private void updatePossible() {
        // The button repeats the loading of the builds if it failed.
        setPossible(offer != null && (builds.isReady() || builds.error().isPresent()));
    }

    private List<Version> fitting() {
        ClientWorld item = selectedWorld();
        if (item == null) {
            String own = content.setup().minecraftVersion();
            // A snapshot only if the client runs it.
            return offer.versions().stream()
                    .filter(candidate -> candidate.id().equals(own) || WorldVersion.isRelease(candidate))
                    .toList();
        }
        return item.version() == null ? offer.versions().stream().filter(WorldVersion::isRelease).toList()
                : item.version().fitting(offer.versions(), offer.published());
    }

    /**
     * Returns null if the user has to choose, because nothing tells which version saved the world.
     */
    private Version suggested(List<Version> fitting) {
        ClientWorld item = selectedWorld();
        if (offer == null) {
            return null;
        }
        String own = content.setup().minecraftVersion();
        Optional<Version> ofClient = first(fitting.stream().filter(candidate -> candidate.id().equals(own)));
        if (item == null) {
            return ofClient
                    .or(() -> first(fitting.stream().filter(Version::stable)))
                    .or(() -> first(fitting.stream()))
                    .orElse(null);
        }
        if (item.version() == null) {
            return null;
        }
        // The mods are made for the version of the client. Otherwise, the one that changes the world the least. The
        // newest one comes first in the list.
        return ofClient.filter(candidate -> hasMods())
                .or(() -> first(fitting.stream().filter(item.version()::isSame)))
                .or(() -> first(fitting.reversed().stream().filter(Version::stable)))
                .or(() -> first(fitting.reversed().stream()))
                .orElse(null);
    }

    private static Optional<Version> first(Stream<Version> versions) {
        return versions.findFirst();
    }

    private boolean hasMods() {
        return scan().filter(scan -> !scan.mods().isEmpty()).isPresent();
    }

    private Optional<ClientScan> scan() {
        return Optional.ofNullable(offer).map(Offer::mods);
    }

    /**
     * The mods that the server needs, if the user wants to copy them.
     */
    private Optional<CopyPlan> plan() {
        return scan().filter(scan -> copyMods.isSelected()).map(scan -> CopyPlan.of(scan, scan.recommended()));
    }

    /**
     * If several files contain the same mod, the user has to choose one after the server is created.
     */
    private List<ModFile> files() {
        return plan().filter(plan -> plan.conflicts().isEmpty()).map(CopyPlan::files).orElse(List.of());
    }

    private boolean isUndecided() {
        return plan().filter(plan -> !plan.conflicts().isEmpty()).isPresent()
                || copyMods.isSelected() && scan().filter(scan -> !scan.undecided().isEmpty()).isPresent();
    }

    private void describePlan() {
        ClientWorld item = selectedWorld();
        details.setText(item == null ? "" : details(item));
        copyMods.setVisible(hasMods());
        modNames.setText(describeMods());
        List<String> lines = new ArrayList<>();
        if (offer != null) {
            describeWorld(item, lines);
            describeModProblems(lines);
        }
        if (content != null && !content.damaged().isEmpty()) {
            lines.add(texts.get("client.damaged", names(content.damaged())));
        }
        notices.getChildren().setAll(lines.stream().map(line -> wide(line, "notice")).toList());
        updatePossible();
        resize();
    }

    private String describeMods() {
        if (offer == null) {
            return "";
        }
        if (offer.mods() == null) {
            return texts.get(content.hasMods() ? "client.mods.no-loader" : "client.mods.none");
        }
        if (offer.mods().mods().isEmpty()) {
            return texts.get("client.mods.none");
        }
        List<ModFile> files = files();
        List<String> lines = new ArrayList<>();
        if (copyMods.isSelected()) {
            lines.add(files.isEmpty() ? texts.get("client.mods.not-needed") : texts.get(
                    "client.mods.needed",
                    files.size(),
                    names(files.stream().map(ModFile::name).toList())
            ));
            int undecided = offer.mods().undecided().size();
            if (undecided > 0) {
                lines.add(texts.get("client.mods.undecided", undecided));
            }
        }
        return String.join("\n", lines);
    }

    private void describeWorld(ClientWorld item, List<String> lines) {
        if (item == null) {
            return;
        }
        Version chosen = version.getValue();
        if (item.version() == null) {
            lines.add(texts.get("client.notice.unknown"));
        } else if (version.getItems().isEmpty()) {
            lines.add(texts.get("client.notice.none", item.version().name()));
        } else if (chosen != null && !item.version().isSame(chosen)) {
            lines.add(texts.get("client.notice.upgrade", item.version().name(), chosen.id()));
        }
        if (item.wasModded() && type.getValue() == ServerType.VANILLA) {
            lines.add(texts.get("client.notice.modded"));
        }
        if (item.owner() == ClientWorld.Owner.LOST || item.owner() == ClientWorld.Owner.OFFLINE) {
            lines.add(texts.get("client.notice.owner." + item.owner()));
        }
    }

    private void describeModProblems(List<String> lines) {
        plan().ifPresent(plan -> {
            if (!plan.missing().isEmpty()) {
                lines.add(texts.get(
                        "mods.missing",
                        names(plan.missing().entrySet().stream()
                                .map(entry -> entry.getKey() + " (" + names(List.copyOf(entry.getValue())) + ")")
                                .toList())
                ));
            }
            if (!plan.files().isEmpty() && version.getValue() != null) {
                GameSetup server = new GameSetup(loader(type.getValue()), version.getValue().id());
                GameSetup.compare(offer.mods().client(), server).stream()
                        .map(warning -> texts.get(warning.key(), warning.arguments().toArray()))
                        .forEach(lines::add);
            }
        });
    }

    private static String names(List<String> names) {
        return names.size() <= MAX_NAMES ? String.join(", ", names)
                : String.join(", ", names.subList(0, MAX_NAMES)) + "...";
    }

    @Override
    void begin() {
        if (offer == null) {
            // The versions could not be loaded.
            load();
            return;
        }
        if (builds.error().isPresent()) {
            builds.load();
            return;
        }
        String serverName = name.getText().trim();
        Path directory;
        try {
            directory = ServerFolder.choose(serverName, location.getText());
        } catch (UserException e) {
            showStatus(texts.describe(e));
            return;
        }
        ClientImport work = new ClientImport(
                content.folder(),
                type.getValue().source(context),
                Objects.requireNonNull(version.getValue()),
                builds.value(),
                files(),
                selectedWorld()
        );
        Path undecided = Optional.of(content.folder()).filter(path -> isUndecided()).orElse(null);
        run(
                texts.get("client.checking"),
                progress -> {
                    try {
                        ClientImport.Result result =
                                work.create(context.manager(), serverName, directory, new Steps(progress));
                        return new Imported(result.server(), result.javaVersion(), undecided);
                    } finally {
                        endInterruption();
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

    /**
     * From now on, the thread is not interrupted anymore. An interruption that came too late is ignored: it must not
     * stop a copy halfway or reach other work, and the progress notices the cancellation anyway.
     */
    private void endInterruption() {
        synchronized (interruption) {
            interruptible = null;
            Thread.interrupted();
        }
    }

    /**
     * Shows the steps, and makes it possible to interrupt those that do not notice a cancellation.
     */
    @RequiredArgsConstructor
    private final class Steps implements ClientImport.Steps {

        private final TransferProgress progress;

        @Override
        public void accept(double share) throws IOException {
            progress.accept(share);
        }

        @Override
        public void downloading() {
            synchronized (interruption) {
                interruptible = Thread.currentThread();
            }
            showStep(texts.get("create.downloading"));
        }

        @Override
        public void installing() {
            showStep(texts.get("create.installing"));
        }

        @Override
        public void copying() {
            endInterruption();
            showStep(texts.get("client.copying"));
        }
    }
}
