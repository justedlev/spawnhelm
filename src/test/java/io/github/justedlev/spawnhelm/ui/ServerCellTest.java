package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.server.AutomaticBackups;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.palexdev.mfxresources.fonts.MFXFontIcon;
import javafx.css.PseudoClass;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ListView;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextBoundsType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loading the class of a cell needs JavaFX, also for a method that only works with text.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(60)
class ServerCellTest {

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({
            "Survival, S", "survival world, SW", "Server 12, S1", "my-old_server, MO", "'  [Test] Мир ', TМ",
            "мир, М", "\uD83D\uDE00 , \uD83D\uDE00", "'!?', !", "'', ''"
    })
    void shortensName(String name, String initials) {
        assertEquals(initials, ServerCell.initials(name));
    }

    private Server addServer() throws Exception {
        ServerManager manager = new ServerManager(AppStorage.inHome(directory), Configuration.defaults().servers());
        Path jar = Files.createFile(Files.createDirectory(directory.resolve("server")).resolve("server.jar"));
        Server server = manager.add(ServerProfile.create("Second world", jar));
        manager.updateBackups(server, new BackupSchedule(6, 10));
        return server;
    }

    /**
     * Shows a server in a list with the real styles.
     */
    private static ServerCell show(Texts texts, Server server, ServerType type, boolean collapsed) {
        ListView<Server> list = new ListView<>();
        list.setCellFactory(
                view -> new ServerCell(texts, () -> null, any -> Optional.ofNullable(type), () -> collapsed));
        list.getItems().add(server);
        VBox sidebar = new VBox(list);
        sidebar.getStyleClass().add("sidebar");
        sidebar.pseudoClassStateChanged(PseudoClass.getPseudoClass("collapsed"), collapsed);
        Scene scene = new Scene(sidebar, collapsed ? 76 : 270, 200);
        scene.getStylesheets().setAll(
                Stream.of("style.css", "theme-light.css")
                        .map(file -> ServerCellTest.class.getResource("/gui/" + file).toExternalForm())
                        .toList()
        );
        sidebar.applyCss();
        sidebar.layout();
        return list.lookupAll(".list-cell").stream()
                .map(ServerCell.class::cast)
                .filter(cell -> !cell.isEmpty())
                .findFirst()
                .orElseThrow();
    }

    private static String icon(Node area) {
        return ((MFXFontIcon) area.lookup(".mfx-font-icon")).getDescription();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void showsAndNamesEveryType(String language) throws Exception {
        Texts texts = new Texts(language);
        Server server = addServer();
        TestWindow.onInterface(() -> {
            // The last one stands for a type that is not known.
            List<ServerType> types = new ArrayList<>(List.of(ServerType.values()));
            types.add(null);
            for (ServerType type : types) {
                String icon = type == null ? ServerType.UNKNOWN_ICON : type.icon();
                String name = type == null ? texts.get("type.unknown") : type.title(texts);
                String description = "Second world, " + name + ", " + texts.get("state.STOPPED");
                ServerCell wide = show(texts, server, type, false);
                ServerCell narrow = show(texts, server, type, true);
                assertEquals(icon, icon(wide.lookup(".tile")));
                assertEquals(icon, icon(narrow.lookup(".server-badge.type")));
                for (ServerCell cell : List.of(wide, narrow)) {
                    assertEquals(description, cell.getAccessibleText());
                    assertEquals(description, cell.getTooltip().getText());
                }
            }
            return null;
        });
    }

    /**
     * The letters, the state, and the warning stay visible next to the type.
     */
    @Test
    void iconsOfNarrowBarDoNotCoverEachOther() throws Exception {
        Texts texts = new Texts("en");
        Server server = addServer();
        TestWindow.onInterface(() -> {
            assertFalse(warning(show(texts, server, ServerType.PAPER, true)).isVisible());
            failBackup(server);
            ServerCell cell = show(texts, server, ServerType.PAPER, true);
            assertTrue(warning(cell).isVisible());
            // Only the letters themselves, without the empty space of their line.
            Text letters = (Text) cell.lookup(".section").lookup(".text");
            letters.setBoundsType(TextBoundsType.VISUAL);
            List<Node> parts = Stream.concat(cell.lookupAll(".server-badge").stream(), Stream.of(letters)).toList();
            assertEquals(4, parts.size());
            for (Node first : parts) {
                Bounds bounds = inScene(first);
                assertTrue(bounds.getWidth() > 0 && inScene(cell).contains(bounds), first + " is cut off");
                parts.stream()
                        .filter(second -> second != first)
                        .forEach(second -> assertFalse(
                                bounds.intersects(inScene(second)),
                                first + " covers " + second
                        ));
            }
            assertEquals(
                    "Second world, Paper, " + texts.get("sidebar.backup-problem", texts.get("state.STOPPED")),
                    cell.getTooltip().getText()
            );
            return null;
        });
    }

    private static Node warning(ServerCell cell) {
        return cell.lookup(".server-badge.warning");
    }

    private static Bounds inScene(Node node) {
        return node.localToScene(node.getBoundsInLocal());
    }

    /**
     * Only the package of the server reports how a backup went.
     */
    private static void failBackup(Server server) throws Exception {
        Method report = AutomaticBackups.class.getDeclaredMethod("setResult", AutomaticBackups.Result.class);
        report.setAccessible(true);
        report.invoke(
                server.automaticBackups(),
                new AutomaticBackups.Result(Instant.now(), null, new IOException("The drive is full"))
        );
    }
}
