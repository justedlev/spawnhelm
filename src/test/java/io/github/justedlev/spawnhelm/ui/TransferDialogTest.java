package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.ServerArchive;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.server.FakeServer;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.Workers;
import javafx.application.ColorScheme;
import javafx.beans.property.SimpleObjectProperty;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.Label;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Exports and imports servers in the dialogs.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(180)
class TransferDialogTest {

    @TempDir
    Path temporary;

    private final Background background = new Background(
            new Workers(Workers.LIGHT, new Workers.Limits(1, 1))
    );
    private ServerManager manager;
    private Server server;
    private TransferDialog<?> dialog;

    @BeforeEach
    void setUp() throws Exception {
        manager = new ServerManager(AppStorage.inHome(temporary.resolve("home")), Configuration.defaults().servers());
        Path folder = Files.createDirectory(temporary.resolve("First"));
        server = manager.add(ServerProfile.create("First", FakeServer.createJar(folder)));
    }

    @AfterEach
    void close() throws Exception {
        TestWindow.onInterface(() -> {
            if (dialog != null && dialog.isShowing()) {
                dialog.close();
            }
            return null;
        });
    }

    private UiContext context(Texts texts) {
        Themes themes = new Themes(
                Theme.DARK,
                new SimpleObjectProperty<>(ColorScheme.DARK),
                theme -> {
                }
        );
        Configuration defaults = Configuration.defaults();
        return new UiContext(
                defaults.downloads(),
                defaults.servers(),
                defaults.folderTimeout(),
                manager,
                temporary.resolve("servers"),
                null,
                null,
                background,
                texts,
                new Dialogs(null, texts, themes),
                address -> {
                },
                language -> {
                },
                Map.of(),
                shortcuts -> {
                },
                true,
                wrap -> {
                },
                true,
                show -> {
                },
                true,
                show -> {
                },
                themes,
                null,
                false
        );
    }

    private <D extends TransferDialog<?>> D show(Callable<D> create) throws Exception {
        return TestWindow.onInterface(() -> {
            D created = create.call();
            dialog = created;
            created.show();
            return created;
        });
    }

    private Button button(ButtonBar.ButtonData data) {
        return dialog.getDialogPane().getButtonTypes().stream()
                .filter(type -> type.getButtonData() == data)
                .map(type -> (Button) dialog.getDialogPane().lookupButton(type))
                .findFirst()
                .orElseThrow();
    }

    private void press(ButtonBar.ButtonData data) throws Exception {
        TestWindow.onInterface(() -> {
            button(data).fire();
            return null;
        });
    }

    private String status() {
        return ((Label) dialog.getDialogPane().lookup("#transferStatus")).getText();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void exportsAndImports(String language) throws Exception {
        UiContext context = context(new Texts(language));
        Path file = temporary.resolve("First.zip");
        ExportDialog export = show(() -> new ExportDialog(context, server));
        TestWindow.onInterface(() -> {
            export.exportTo(file);
            return null;
        });
        TestWindow.awaitTrue("The dialog is still open", () -> !export.isShowing());
        assertEquals(file, export.getResult());

        ServerArchive archive = ServerArchive.read(file);
        ImportDialog imported = show(() -> new ImportDialog(context, archive));
        press(ButtonBar.ButtonData.OK_DONE);
        TestWindow.awaitTrue("The dialog is still open", () -> !imported.isShowing());
        assertEquals(List.of(server, imported.getResult()), manager.servers());
        assertEquals(
                temporary.resolve("servers/First"),
                imported.getResult().profile().directoryPath()
        );
    }

    @Test
    void showsWhyExportFailed() throws Exception {
        Texts texts = new Texts("en");
        UiContext context = context(texts);
        ExportDialog export = show(() -> new ExportDialog(context, server));
        Path folder = server.profile().directoryPath();
        TestWindow.onInterface(() -> {
            export.exportTo(folder.resolve("a.zip"));
            return null;
        });
        TestWindow.awaitTrue(
                "The error is not shown",
                () -> status().equals(texts.get("error.export.link-loop", folder))
        );
        assertFalse(TestWindow.onInterface(() -> button(ButtonBar.ButtonData.OK_DONE).isDisabled()));
        // The message has several lines, which must not push the buttons out of the window.
        TestWindow.awaitTrue("The buttons are not visible", () -> isInWindow(button(ButtonBar.ButtonData.OK_DONE)));
        try (Stream<Path> files = Files.list(folder)) {
            assertEquals(1, files.count());
        }
        press(ButtonBar.ButtonData.CANCEL_CLOSE);
        TestWindow.awaitTrue("The dialog is still open", () -> !export.isShowing());
        assertNull(export.getResult());
    }

    /**
     * The user has to notice all arguments, so they must not be cut off without a clear sign.
     */
    @Test
    void showsArgumentsOfImportedServer() throws Exception {
        ServerProfile profile = server.profile();
        Path file = temporary.resolve("First.zip");
        ServerArchive.write(
                new ServerProfile(
                        profile.id(),
                        profile.name(),
                        profile.directory(),
                        profile.jarName(),
                        1024,
                        1024,
                        "",
                        "-Dfirst=1 " + "-Dexample.of.a.long.argument=1 ".repeat(4) + "-Dlast=1",
                        "",
                        false,
                        false,
                        false
                ),
                BackupSchedule.OFF,
                new ServerArchive.Parts(false, false),
                file,
                share -> {
                }
        );
        ServerArchive archive = ServerArchive.read(file);
        show(() -> new ImportDialog(context(new Texts("en")), archive));
        TestWindow.awaitTrue(
                "Not all arguments are visible",
                () -> {
                    Label arguments = (Label) dialog.getDialogPane().lookup("#importJavaArguments");
                    return arguments.getHeight() > 40 && arguments.getHeight()
                            <= viewport(arguments).getLayoutBounds().getHeight();
                }
        );
        assertTrue(TestWindow.onInterface(() -> isInWindow(button(ButtonBar.ButtonData.OK_DONE))));
    }

    private static Node viewport(Node content) {
        return Stream.iterate(content, Node::getParent)
                .filter(node -> node.getStyleClass().contains("viewport"))
                .findFirst()
                .orElseThrow();
    }

    private static boolean isInWindow(Node node) {
        return node.localToScene(node.getLayoutBounds()).getMaxY() <= node.getScene().getHeight();
    }

    /**
     * Otherwise, the application could end before the unfinished files are deleted.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void staysOpenUntilEverythingIsUndone(boolean withButton) throws Exception {
        CountDownLatch undone = new CountDownLatch(1);
        ControlledDialog controlled = show(() -> new ControlledDialog(
                context(new Texts("en")),
                progress -> {
                    try {
                        while (true) {
                            progress.accept(0.5);
                            Thread.sleep(5);
                        }
                    } catch (IOException e) {
                        undone.await();
                        throw e;
                    }
                }
        ));
        press(ButtonBar.ButtonData.OK_DONE);
        assertTrue(TestWindow.onInterface(() -> button(ButtonBar.ButtonData.OK_DONE).isDisabled()));
        if (withButton) {
            press(ButtonBar.ButtonData.CANCEL_CLOSE);
        } else {
            closeWindow();
        }
        assertEquals(new Texts("en").get("transfer.canceling"), TestWindow.onInterface(this::status));
        assertTrue(TestWindow.onInterface(controlled::isShowing));
        undone.countDown();
        TestWindow.awaitTrue("The dialog is still open", () -> !controlled.isShowing());
        assertNull(controlled.getResult());
    }

    /**
     * A server that is already in the list must also appear in the window.
     */
    @Test
    void cancelingTooLateKeepsResult() throws Exception {
        CountDownLatch canceled = new CountDownLatch(1);
        ControlledDialog controlled = show(() -> new ControlledDialog(
                context(new Texts("en")),
                progress -> {
                    canceled.await();
                    return "done";
                }
        ));
        press(ButtonBar.ButtonData.OK_DONE);
        press(ButtonBar.ButtonData.CANCEL_CLOSE);
        canceled.countDown();
        TestWindow.awaitTrue("The dialog is still open", () -> !controlled.isShowing());
        assertEquals("done", controlled.getResult());
    }

    /**
     * Nothing has begun, so the user does not have to wait for the other work.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waitingWorkIsCanceledAtOnce(boolean withButton) throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        occupy(finish);
        try {
            ControlledDialog controlled = show(() -> new ControlledDialog(
                    context(new Texts("en")),
                    progress -> fail("Must not run")
            ));
            press(ButtonBar.ButtonData.OK_DONE);
            assertEquals(new Texts("en").get("work.waiting"), TestWindow.onInterface(this::status));
            if (withButton) {
                press(ButtonBar.ButtonData.CANCEL_CLOSE);
            } else {
                closeWindow();
            }
            assertFalse(TestWindow.onInterface(controlled::isShowing));
            assertNull(controlled.getResult());
        } finally {
            finish.countDown();
        }
    }

    @Test
    void waitingWorkBeginsByItself() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        occupy(finish);
        ControlledDialog controlled = show(() -> new ControlledDialog(
                context(new Texts("en")),
                progress -> {
                    end.await();
                    return "done";
                }
        ));
        press(ButtonBar.ButtonData.OK_DONE);
        finish.countDown();
        TestWindow.awaitTrue("The beginning is not shown", () -> status().equals("Working"));
        end.countDown();
        TestWindow.awaitTrue("The dialog is still open", () -> !controlled.isShowing());
        assertEquals("done", controlled.getResult());
    }

    @Test
    void tooMuchWaitingWorkCanBeRepeated() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        occupy(finish);
        Background.Task<?> waiting = occupy(finish);
        ControlledDialog controlled = show(() -> new ControlledDialog(
                context(new Texts("en")),
                progress -> "done"
        ));
        press(ButtonBar.ButtonData.OK_DONE);
        TestWindow.awaitTrue(
                "The refusal is not shown",
                () -> status().equals(new Texts("en").get("error.background.full"))
        );
        finish.countDown();
        waiting.get();
        press(ButtonBar.ButtonData.OK_DONE);
        TestWindow.awaitTrue("The dialog is still open", () -> !controlled.isShowing());
        assertEquals("done", controlled.getResult());
    }

    /**
     * Takes the only place for heavy work, or waits for it. Returns when the queue does not change anymore.
     */
    private Background.Task<?> occupy(CountDownLatch finish) throws Exception {
        CountDownLatch begun = new CountDownLatch(1);
        Background.Task<?> task = TestWindow.onInterface(() -> background.runHeavy(
                () -> {
                    begun.countDown();
                    finish.await();
                    return null;
                },
                waiting -> begun.countDown(),
                result -> {
                },
                error -> {
                },
                () -> {
                }
        ));
        begun.await();
        return task;
    }

    private void closeWindow() throws Exception {
        TestWindow.onInterface(() -> {
            Window window = dialog.getDialogPane().getScene().getWindow();
            Event.fireEvent(window, new WindowEvent(window, WindowEvent.WINDOW_CLOSE_REQUEST));
            return null;
        });
    }

    private static final class ControlledDialog extends TransferDialog<String> {

        private final Work<String> work;

        private ControlledDialog(UiContext context, Work<String> work) {
            super(context, "Test", "Begin");
            this.work = work;
        }

        @Override
        void begin() {
            run("Working", work);
        }
    }
}
