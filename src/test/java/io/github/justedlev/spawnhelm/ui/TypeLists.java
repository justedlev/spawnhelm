package io.github.justedlev.spawnhelm.ui;

import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.layout.Pane;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks the list of server types, which two dialogs have.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TypeLists {

    /**
     * Chooses each type, and compares the names and icons in the closed box and in the open list.
     */
    static void assertIcons(ComboBox<ServerType> box, Texts texts) throws Exception {
        List<String> expected = box.getItems().stream().map(type -> type.title(texts) + " " + type.icon()).toList();
        for (int i = 0; i < expected.size(); i++) {
            int index = i;
            assertEquals(
                    expected.get(index),
                    TestWindow.onInterface(() -> {
                        box.getSelectionModel().select(index);
                        return describe(box.getButtonCell());
                    })
            );
            // What screen readers read.
            assertEquals(box.getValue().title(texts), box.getConverter().toString(box.getValue()));
        }
        TestWindow.onInterface(() -> {
            // The dialog disables the box while the versions are loaded.
            box.setDisable(false);
            box.show();
            return null;
        });
        TestWindow.awaitTrue(
                "The open list does not show " + expected,
                () -> expected.equals(shownCells(box).map(TypeLists::describe).toList())
        );
        TestWindow.onInterface(() -> {
            box.hide();
            return null;
        });
    }

    private static Stream<ListCell<?>> shownCells(ComboBox<ServerType> box) {
        Node list = ((ComboBoxListViewSkin<?>) box.getSkin()).getPopupContent();
        return list.lookupAll(".list-cell").stream()
                .<ListCell<?>>map(node -> (ListCell<?>) node)
                .filter(cell -> cell.isVisible() && !cell.isEmpty())
                .sorted(Comparator.comparingInt(ListCell::getIndex));
    }

    private static String describe(ListCell<?> cell) {
        MFXFontIcon icon = (MFXFontIcon) ((Pane) cell.getGraphic()).getChildren().getFirst();
        return cell.getText() + " " + icon.getDescription();
    }
}
