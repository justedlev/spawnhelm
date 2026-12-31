package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerState;
import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import javafx.css.PseudoClass;
import javafx.geometry.HPos;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A server in the sidebar, with its type and state. In the narrow bar, it has only an icon with the initials of its
 * name.
 */
final class ServerCell extends ListCell<Server> {

    /**
     * Marks the server whose menu is open, which can be another one than the selected server.
     */
    private static final PseudoClass MENU_OPEN = PseudoClass.getPseudoClass("menu-open");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    private final Texts texts;
    private final Supplier<Server> menuServer;
    private final Function<Server, Optional<ServerType>> types;
    private final BooleanSupplier collapsed;
    private final Label name = new Label();
    private final Label status = new Label();
    private final MFXFontIcon typeIcon = new MFXFontIcon(ServerType.UNKNOWN_ICON, 14);
    private final StackPane icon = new StackPane(typeIcon);
    private final HBox content = new HBox(10, icon, new VBox(name, status));
    private final Label initials = new Label();
    private final StackPane stateBadge = badge(Pos.BOTTOM_RIGHT);
    private final StackPane backupBadge = badge(Pos.TOP_RIGHT);
    private final MFXFontIcon smallTypeIcon = new MFXFontIcon(ServerType.UNKNOWN_ICON, 10);
    private final StackPane typeBadge = badge(Pos.TOP_LEFT);
    private final StackPane collapsedIcon = new StackPane(initials, typeBadge, stateBadge, backupBadge);
    private final Tooltip tooltip = new Tooltip();

    /**
     * @param menuServer the server whose menu is open, or null
     * @param types      the type of a server if it is known. Called for each update, so it must not read files.
     * @param collapsed  whether the list is only a narrow bar
     */
    ServerCell(
            Texts texts,
            Supplier<Server> menuServer,
            Function<Server, Optional<ServerType>> types,
            BooleanSupplier collapsed
    ) {
        this.texts = texts;
        this.menuServer = menuServer;
        this.types = types;
        this.collapsed = collapsed;
        content.setAlignment(Pos.CENTER_LEFT);
        name.getStyleClass().add("section");
        initials.getStyleClass().add("section");
        initials.setMinWidth(USE_PREF_SIZE);
        typeBadge.getStyleClass().add("type");
        typeBadge.getChildren().setAll(smallTypeIcon);
        backupBadge.getStyleClass().add("warning");
        backupBadge.getChildren().setAll(new MFXFontIcon("fas-triangle-exclamation", 9));
        setPrefWidth(0);
    }

    /**
     * The style class for the color of a state.
     */
    static String styleClass(ServerState state) {
        return state.name().toLowerCase(Locale.ROOT);
    }

    /**
     * The first characters of the first two words, for example "S1" for "Server 1".
     */
    static String initials(String name) {
        String initials = WORD.matcher(name).results()
                .limit(2)
                .map(word -> firstCharacter(word.group()))
                .collect(Collectors.joining());
        return initials.isEmpty() ? firstCharacter(name) : initials.toUpperCase(Locale.ROOT);
    }

    /**
     * One character can consist of two values of type {@code char}, for example an emoji.
     */
    private static String firstCharacter(String text) {
        return text.codePoints().limit(1).mapToObj(Character::toString).collect(Collectors.joining());
    }

    /**
     * A small icon on a corner of the tile, and a little outside of it.
     */
    private static StackPane badge(Pos corner) {
        StackPane badge = new StackPane();
        badge.getStyleClass().add("server-badge");
        StackPane.setAlignment(badge, corner);
        badge.setTranslateX(corner.getHpos() == HPos.LEFT ? -5 : 5);
        badge.setTranslateY(corner.getVpos() == VPos.TOP ? -5 : 5);
        return badge;
    }

    private static String badgeIcon(ServerState state) {
        return switch (state) {
            case STOPPED -> "fas-stop";
            case STARTING -> "fas-arrow-up";
            case RUNNING -> "fas-play";
            case STOPPING -> "fas-arrow-down";
            case CRASHED -> "fas-xmark";
        };
    }

    @Override
    protected void updateItem(Server server, boolean empty) {
        super.updateItem(server, empty);
        if (empty) {
            setGraphic(null);
            setAccessibleText(null);
            setTooltip(null);
        }
        pseudoClassStateChanged(MENU_OPEN, !empty && server == menuServer.get());
        if (!empty) {
            ServerState state = server.process().state();
            name.setText(server.profile().name());
            boolean backupProblem = server.automaticBackups().hasProblem();
            String stateText = texts.get("state." + state);
            String statusText = backupProblem ? texts.get("sidebar.backup-problem", stateText) : stateText;
            status.setText(statusText);
            status.getStyleClass().setAll("label", "caption", backupProblem ? "warning" : styleClass(state));
            icon.getStyleClass().setAll("tile", styleClass(state));
            initials.setText(initials(server.profile().name()));
            stateBadge.getChildren().setAll(new MFXFontIcon(badgeIcon(state), 9));
            backupBadge.setVisible(backupProblem);
            collapsedIcon.getStyleClass().setAll("tile", "server-icon", styleClass(state));
            Optional<ServerType> type = types.apply(server);
            String symbol = type.map(ServerType::icon).orElse(ServerType.UNKNOWN_ICON);
            typeIcon.setDescription(symbol);
            smallTypeIcon.setDescription(symbol);
            String description = texts.get(
                    "sidebar.server",
                    server.profile().name(),
                    type.map(known -> known.title(texts)).orElse(texts.get("type.unknown")),
                    statusText
            );
            setAccessibleText(description);
            tooltip.setText(description);
            setTooltip(tooltip);
            setGraphic(collapsed.getAsBoolean() ? collapsedIcon : content);
        }
    }
}
