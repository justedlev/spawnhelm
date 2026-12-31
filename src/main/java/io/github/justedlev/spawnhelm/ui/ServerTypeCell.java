package io.github.justedlev.spawnhelm.ui;

import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.layout.StackPane;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * A type of server with its icon, in a list that the user can choose from.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class ServerTypeCell extends ListCell<ServerType> {

    private final Texts texts;
    private final MFXFontIcon symbol = new MFXFontIcon(ServerType.UNKNOWN_ICON, 14);
    private final StackPane icon = new StackPane(symbol);

    /**
     * Shows the icons in the open list and in the closed box.
     */
    static void showIn(ComboBox<ServerType> box, Texts texts) {
        // The cells do not need it, but screen readers read the chosen value from it.
        box.setConverter(new DisplayConverter<>(type -> type.title(texts)));
        box.setCellFactory(list -> new ServerTypeCell(texts));
        box.setButtonCell(new ServerTypeCell(texts));
    }

    @Override
    protected void updateItem(ServerType type, boolean empty) {
        super.updateItem(type, empty);
        if (empty || type == null) {
            setText(null);
            setGraphic(null);
        } else {
            // The icons have different widths, and the names begin at the same place.
            icon.getStyleClass().setAll("type-icon");
            symbol.setDescription(type.icon());
            setText(type.title(texts));
            setGraphic(icon);
        }
    }
}
