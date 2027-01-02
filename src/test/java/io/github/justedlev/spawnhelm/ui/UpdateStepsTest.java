package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.download.FakeService;
import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.files.Checksums;
import io.github.justedlev.spawnhelm.model.Theme;
import io.github.justedlev.spawnhelm.server.Workers;
import io.github.justedlev.spawnhelm.update.InstalledCopy;
import io.github.justedlev.spawnhelm.update.PackageType;
import io.github.justedlev.spawnhelm.update.PreparedUpdate;
import io.github.justedlev.spawnhelm.update.Updater;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Leads through an update with the real windows, but without replacing anything.
 */
@ExtendWith(JavaFxExtension.class)
@Timeout(120)
class UpdateStepsTest {

    private static final byte[] CONTENT = "package".getBytes(StandardCharsets.UTF_8);

    /**
     * Writes down which steps were called.
     */
    private final class FakeUpdate implements PreparedUpdate {

        private UserException beginFailure;
        private IOException finishFailure;
        private Runnable duringBegin = () -> {
        };
        private volatile boolean installed;

        @Override
        public void begin() throws UserException {
            steps.add("begin");
            duringBegin.run();
            if (beginFailure != null) {
                throw beginFailure;
            }
        }

        @Override
        public void cancel() {
            steps.add("cancel");
            continued.countDown();
        }

        @Override
        public boolean isInstalled() {
            return installed;
        }

        @Override
        public void finish() throws IOException {
            steps.add("finish");
            if (finishFailure != null) {
                throw finishFailure;
            }
        }

        @Override
        public void discard() {
            steps.add("discard");
        }
    }

    @TempDir
    Path temporary;

    private final Workers workers = new Workers();
    private final Background background = new Background(workers);
    private final BlockingQueue<String> steps = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> opened = new LinkedBlockingQueue<>();
    private final FakeUpdate update = new FakeUpdate();
    /**
     * Lets the installation wait until the user has canceled it.
     */
    private final CountDownLatch continued = new CountDownLatch(1);
    private volatile boolean busy;
    private FakeService service;
    private Path file;
    private Release release;
    private Texts texts;
    private UpdateSteps updates;
    private String title;

    @BeforeEach
    void setUp() throws Exception {
        service = new FakeService();
        file = Files.write(temporary.resolve("content"), CONTENT);
    }

    @AfterEach
    void tearDown() throws Exception {
        TestWindow.awaitNoDialogs();
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(Duration.ofSeconds(20)));
        service.close();
    }

    private void prepare(String language, PackageType type) throws Exception {
        String name = type.fileName("1.1.0");
        service.serve("/v1.1.0/" + name, CONTENT);
        release = new Release(
                "1.1.0",
                "1.1.0\n\nNew things",
                List.of(new Release.File(name, CONTENT.length, Checksums.of(file, "SHA-256")))
        );
        texts = new Texts(language);
        title = texts.get("update.title", "1.1.0");
        Updater updater = new Updater(
                new InstalledCopy(type, temporary.resolve("app/bin/Spawnhelm")),
                new Downloader("spawnhelm (https://github.com/justedlev/spawnhelm)", Duration.ofSeconds(10)),
                service.uri(),
                temporary.resolve("programs")
        );
        Themes themes = new Themes(
                Theme.DARK,
                new SimpleObjectProperty<>(ColorScheme.DARK),
                theme -> {
                }
        );
        Configuration defaults = Configuration.defaults();
        UiContext context = new UiContext(
                defaults.downloads(),
                defaults.servers(),
                defaults.folderTimeout(),
                null,
                null,
                temporary,
                null,
                null,
                null,
                null,
                background,
                texts,
                new Dialogs(null, texts, themes),
                opened::add,
                code -> {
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
                updater,
                false
        );
        updates = new UpdateSteps(context, () -> busy, () -> steps.add("end"));
    }

    private void install() {
        Platform.runLater(() -> updates.install(release, update));
    }

    private void press(String key) throws Exception {
        TestWindow.answer(title, texts.get(key));
    }

    private static Node find(String id) {
        return List.copyOf(Window.getWindows()).stream()
                .map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance)
                .map(pane -> pane.lookup(id))
                .filter(node -> node != null)
                .findFirst()
                .orElse(null);
    }

    private void awaitStatus(String text) throws Exception {
        TestWindow.awaitTrue(
                "The status is not: " + text,
                () -> find("#transferStatus") instanceof Label label && text.equals(label.getText())
        );
    }

    private void assertSteps(String... expected) throws Exception {
        for (String step : expected) {
            assertEquals(step, steps.poll(20, TimeUnit.SECONDS));
        }
        assertNull(steps.poll(200, TimeUnit.MILLISECONDS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void downloadsAndAsksAgain(String language) throws Exception {
        prepare(language, PackageType.EXE);
        Platform.runLater(() -> updates.run(release));
        TestWindow.awaitTrue(
                "The changes are not shown",
                () -> find("#updateChanges") instanceof TextArea area && area.getText().contains("New things")
        );
        assertTrue(service.requests().isEmpty());
        press("update.download");
        TestWindow.awaitDialog(title, texts.get("update.install"));
        assertEquals(1, service.requests().size());
        press("action.cancel");
        assertSteps();
    }

    @Test
    void downloadsNothingIfUserCancels() throws Exception {
        prepare("en", PackageType.EXE);
        Platform.runLater(() -> updates.run(release));
        press("action.cancel");
        TestWindow.awaitNoDialogs();
        assertTrue(service.requests().isEmpty());
        assertSteps();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void explainsFailedDownloadAndOffersPage(String language) throws Exception {
        prepare(language, PackageType.EXE);
        service.serve("/v1.1.0/Spawnhelm-1.1.0.exe", "PACKAGE".getBytes(StandardCharsets.UTF_8));
        Platform.runLater(() -> updates.run(release));
        press("update.download");
        awaitStatus(texts.get("error.download.checksum"));
        TestWindow.onInterface(() -> {
            find(".hyperlink").fireEvent(new ActionEvent());
            return null;
        });
        assertEquals("https://github.com/justedlev/spawnhelm/releases/tag/v1.1.0", opened.poll(5, TimeUnit.SECONDS));
        press("action.cancel");
        assertSteps();
    }

    @Test
    void refusesWhileSomethingIsRunning() throws Exception {
        prepare("en", PackageType.EXE);
        busy = true;
        Platform.runLater(() -> updates.run(release));
        TestWindow.answerMessage(texts.get("update.busy"), texts.get("action.close"));
        assertTrue(service.requests().isEmpty());
        assertSteps();
    }

    /**
     * Each kind has its own explanation of what is going to happen.
     */
    @ParameterizedTest
    @EnumSource(PackageType.class)
    void installsAndEnds(PackageType type) throws Exception {
        prepare("ru", type);
        install();
        TestWindow.awaitDialog(title, texts.get("update.install"));
        assertSteps();
        press("update.install");
        assertSteps("begin", "finish", "end");
    }

    @Test
    void discardsUpdateThatUserDoesNotWant() throws Exception {
        prepare("en", PackageType.EXE);
        install();
        press("action.cancel");
        assertSteps("discard");
    }

    @Test
    void checksAgainBeforeInstalling() throws Exception {
        prepare("en", PackageType.EXE);
        busy = true;
        install();
        press("update.install");
        awaitStatus(texts.get("update.busy"));
        assertSteps();
        busy = false;
        press("update.install");
        assertSteps("begin", "finish", "end");
    }

    /**
     * A backup could begin while the process that installs the update is started.
     */
    @Test
    void checksAgainBeforeClosing() throws Exception {
        prepare("en", PackageType.EXE);
        update.duringBegin = () -> busy = true;
        install();
        press("update.install");
        TestWindow.answerMessage(texts.get("update.busy"), texts.get("action.close"));
        assertSteps("begin", "discard");
    }

    /**
     * The next start uses the new version then, so the user must not start the update again.
     */
    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void busyAfterInstallationExplainsNextStart(String language) throws Exception {
        prepare(language, PackageType.DEB);
        update.duringBegin = () -> {
            busy = true;
            update.installed = true;
        };
        install();
        press("update.install");
        TestWindow.answerMessage(texts.get("update.installed", "1.1.0"), texts.get("action.close"));
        assertSteps("begin", "discard");
    }

    /**
     * Canceling cannot always stop the installation, but Spawnhelm must never close after it.
     */
    @ParameterizedTest
    @CsvSource({"en, EXE, false", "ru, PORTABLE_LINUX, false", "en, DEB, true", "ru, RPM, true"})
    void cancelingKeepsApplicationOpen(String language, PackageType type, boolean installed) throws Exception {
        prepare(language, type);
        update.duringBegin = () -> {
            awaitCancellation();
            update.installed = installed;
        };
        install();
        press("update.install");
        assertEquals("begin", steps.poll(20, TimeUnit.SECONDS));
        press("action.cancel");
        if (installed) {
            TestWindow.answerMessage(texts.get("update.installed", "1.1.0"), texts.get("action.close"));
        }
        assertSteps("cancel", "discard");
        TestWindow.awaitNoDialogs();
    }

    /**
     * As if the system had asked for the password until then.
     */
    @ParameterizedTest
    @ValueSource(strings = {"en", "ru"})
    void cancelingWhileSystemAsksInstallsNothing(String language) throws Exception {
        prepare(language, PackageType.DEB);
        update.duringBegin = this::awaitCancellation;
        update.beginFailure = new UserException("error.update.failed", "-");
        install();
        press("update.install");
        assertEquals("begin", steps.poll(20, TimeUnit.SECONDS));
        press("action.cancel");
        assertSteps("cancel", "discard");
        TestWindow.awaitNoDialogs();
    }

    private void awaitCancellation() {
        try {
            assertTrue(continued.await(20, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @ParameterizedTest
    @CsvSource({"en, error.update.refused", "ru, error.update.refused", "ru, error.update.in-use"})
    void failedInstallationKeepsApplicationOpen(String language, String key) throws Exception {
        prepare(language, PackageType.DEB);
        update.beginFailure = new UserException(key, "/opt/spawnhelm");
        install();
        press("update.install");
        awaitStatus(texts.get(key, "/opt/spawnhelm"));
        assertTrue(TestWindow.onInterface(() -> find(".hyperlink") instanceof Hyperlink link && !link.isDisabled()));
        press("action.cancel");
        assertSteps("begin", "discard");
    }

    @Test
    void failedLastStepKeepsApplicationOpen() throws Exception {
        prepare("en", PackageType.PORTABLE_LINUX);
        update.finishFailure = new IOException("full");
        install();
        press("update.install");
        TestWindow.answer(texts.get("error.title"), texts.get("action.close"));
        assertSteps("begin", "finish", "discard");
    }
}
