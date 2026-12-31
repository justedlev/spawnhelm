package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.files.StorageUse;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;
import io.github.justedlev.spawnhelm.server.AutomaticBackups;
import io.github.justedlev.spawnhelm.server.JavaVersion;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerBackups;
import io.github.justedlev.spawnhelm.server.ServerProcess;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import io.vavr.control.Try;
import javafx.fxml.FXML;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The part of the dashboard with details that change rarely, most of them also known for a stopped server.
 */
public class DetailsController {

    private static final String UNKNOWN = "\u2013";
    /**
     * Reading large worlds is slow and keeps the disk busy.
     */
    private static final Duration PAUSE = Duration.ofMinutes(1);

    /**
     * What the files of a server tell quickly.
     *
     * @param java       the version, or an empty string if it is not known
     * @param lastBackup when the newest backup was made, or null if there is none
     * @param automatic  whether automatic backups work with the type of the server
     */
    private record Facts(ServerSoftware software, String java, Instant lastBackup, boolean automatic) {
    }

    private final Texts texts;
    private final UsageTexts usageTexts;
    private final ServerBackups backups;
    private final Clock clock = Clock.systemDefaultZone();
    private final LatestValue<Facts> facts;
    private final LatestValue<StorageUse> storage;
    private final MFXFontIcon typeIcon = new MFXFontIcon(ServerType.UNKNOWN_ICON, 14);
    private final Tooltip typeName = new Tooltip();

    @FXML
    private Label lastStart;
    @FXML
    private Label crashes;
    @FXML
    private Label automaticRestarts;
    @FXML
    private Label serverType;
    @FXML
    private Label minecraftVersion;
    @FXML
    private Label javaVersion;
    @FXML
    private Label worldsSize;
    @FXML
    private Label backupsSize;
    @FXML
    private Label totalSize;
    @FXML
    private Label freeSpace;
    @FXML
    private Label lastBackup;
    @FXML
    private Label backupResult;
    @FXML
    private Label nextBackup;

    public DetailsController(UiContext context) {
        texts = context.texts();
        usageTexts = new UsageTexts(texts);
        backups = context.backups();
        facts = new LatestValue<>(context.background(), PAUSE, this::readFacts);
        storage = new LatestValue<>(
                context.background(),
                PAUSE,
                server -> StorageUse.measure(server.profile().directoryPath())
        );
    }

    @FXML
    void initialize() {
        serverType.setGraphic(typeIcon);
        serverType.setTooltip(typeName);
    }

    private Facts readFacts(Server server) {
        return new Facts(
                ServerSoftware.detect(server.profile()),
                JavaVersion.of(server.profile()).orElse(""),
                // The tab with the backups shows the error.
                Try.of(() -> backups.last(server))
                        .recover(IOException.class, e -> Optional.empty())
                        .get()
                        .orElse(null),
                backups.allowsAutomatic(server)
        );
    }

    /**
     * @param server  the selected server, or null if there is none
     * @param visible whether the dashboard is shown
     */
    void refresh(Server server, boolean visible) {
        // A backup or a deletion changes the files, and Windows cannot delete them while they are read.
        boolean allowed = server != null && visible && !server.isBusy();
        facts.refresh(server, allowed);
        storage.refresh(server, allowed);
        if (server == null || !visible) {
            return;
        }
        showStatus(server.process());
        ServerSoftware software = facts.get().map(Facts::software).orElse(new ServerSoftware("", ""));
        showType(software);
        minecraftVersion.setText(orDash(software.minecraftVersion()));
        javaVersion.setText(orDash(facts.get().map(Facts::java).orElse("")));
        StorageUse used = storage.get().orElse(StorageUse.UNKNOWN);
        worldsSize.setText(usageTexts.size(used.worlds()));
        backupsSize.setText(usageTexts.size(used.backups()));
        totalSize.setText(usageTexts.size(used.total()));
        freeSpace.setText(usageTexts.size(used.free()));
        ServerBackups.Snapshot current = backups.snapshot(server);
        showLastBackup(current.result(), facts.get().map(Facts::lastBackup).orElse(null));
        nextBackup.setText(describeNext(current));
    }

    private void showType(ServerSoftware software) {
        Optional<ServerType> type = ServerType.of(software);
        String name = type.map(known -> known.title(texts)).orElse(texts.get("type.unknown"));
        typeIcon.setDescription(type.map(ServerType::icon).orElse(ServerType.UNKNOWN_ICON));
        typeName.setText(name);
        serverType.setText(orDash(software.type()));
        // A screen reader would read a dash, or nothing.
        serverType.setAccessibleText(name);
    }

    private void showStatus(ServerProcess process) {
        // Before the first start, nothing is known about earlier crashes.
        Optional<Instant> started = process.lastStart();
        lastStart.setText(started.map(texts::dateAndTime).orElse(UNKNOWN));
        crashes.setText(started.map(time -> String.valueOf(process.crashes())).orElse(UNKNOWN));
        automaticRestarts.setText(started.map(time -> String.valueOf(process.automaticRestarts())).orElse(UNKNOWN));
    }

    /**
     * Shows the last attempt, which can be a failed automatic backup.
     *
     * @param result  how the last automatic backup went, or null if this is not known
     * @param created when the newest existing backup was made, or null if there is none
     */
    private void showLastBackup(AutomaticBackups.Result result, Instant created) {
        // A newer backup, for example one that the user made, replaces the old result.
        boolean problem = result != null && result.error() != null
                && (created == null || result.time().isAfter(created));
        boolean failed = problem && result.created() == null;
        Instant time = failed ? result.time() : created;
        lastBackup.setText(time == null ? UNKNOWN : texts.dateAndTime(time));
        backupResult.getStyleClass().removeAll("crashed", "warning");
        if (failed) {
            backupResult.setText(texts.get("overview.backup.failed"));
            backupResult.getStyleClass().add("crashed");
        } else if (problem) {
            // The backup was made, but old ones could not be deleted.
            backupResult.setText(texts.get("overview.backup.problem"));
            backupResult.getStyleClass().add("warning");
        } else {
            // An unfinished backup never gets the name of a backup, so an existing one was successful.
            backupResult.setText(time == null ? UNKNOWN : texts.get("overview.backup.successful"));
        }
    }

    private String describeNext(ServerBackups.Snapshot current) {
        if (current.working()) {
            return texts.get("overview.backup.next.running");
        }
        if (!current.schedule().enabled()) {
            return texts.get("overview.backup.next.off");
        }
        if (!facts.get().map(Facts::automatic).orElse(true)) {
            return texts.get("overview.backup.next.folia");
        }
        if (current.next() == null) {
            return UNKNOWN;
        }
        if (current.next().isAfter(clock.instant())) {
            return texts.dateAndTime(current.next());
        }
        return texts.get(current.state() == ServerState.RUNNING
                ? "overview.backup.next.soon" : "overview.backup.next.start");
    }

    private static String orDash(String value) {
        return value.isEmpty() ? UNKNOWN : value;
    }
}
