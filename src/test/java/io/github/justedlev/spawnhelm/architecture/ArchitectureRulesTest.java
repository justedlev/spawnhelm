package io.github.justedlev.spawnhelm.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import io.github.justedlev.spawnhelm.architecture.sample.SpawnhelmApplication;
import io.github.justedlev.spawnhelm.architecture.sample.StartWithColor;
import io.github.justedlev.spawnhelm.architecture.sample.download.Catalog;
import io.github.justedlev.spawnhelm.architecture.sample.files.FileWithButton;
import io.github.justedlev.spawnhelm.architecture.sample.files.FileWithColor;
import io.github.justedlev.spawnhelm.architecture.sample.files.FileWithWindow;
import io.github.justedlev.spawnhelm.architecture.sample.files.NewStorage;
import io.github.justedlev.spawnhelm.architecture.sample.files.Storage;
import io.github.justedlev.spawnhelm.architecture.sample.files.StorageWithoutServer;
import io.github.justedlev.spawnhelm.architecture.sample.model.Profile;
import io.github.justedlev.spawnhelm.architecture.sample.model.ProfileWithCatalog;
import io.github.justedlev.spawnhelm.architecture.sample.server.Server;
import io.github.justedlev.spawnhelm.architecture.sample.server.ServerWithWorld;
import io.github.justedlev.spawnhelm.architecture.sample.ui.Window;
import io.github.justedlev.spawnhelm.architecture.sample.unknown.Tool;
import io.github.justedlev.spawnhelm.architecture.sample.worlds.World;
import io.github.justedlev.spawnhelm.architecture.sample.worlds.WorldWithFiles;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shows with the classes in {@code sample} that the rules find violations, and that they say where. The samples are
 * test classes, so {@link ArchitectureTest} does not read them.
 */
class ArchitectureRulesTest {

    private final ArchitectureRules rules = new ArchitectureRules(SpawnhelmApplication.class.getPackageName());

    @Test
    void allowsJavaFxInInterfaceAndApplication() {
        rules.onlyInterfaceUsesJavaFx().check(read(SpawnhelmApplication.class, Window.class, Profile.class));
    }

    @Test
    void findsJavaFxOutsideInterface() {
        assertFindsJavaFx(FileWithColor.class, "javafx.scene.paint.Color");
        assertFindsJavaFx(FileWithButton.class, "io.github.palexdev.materialfx.controls.MFXButton");
        // SpawnhelmApplication is the only exception in the root package.
        assertFindsJavaFx(StartWithColor.class, "javafx.scene.paint.Color");
    }

    @Test
    void allowsWrongDirectionWithoutCycle() {
        rules.checkCycles(read(Storage.class));
        rules.checkCycles(read(StorageWithoutServer.class, Server.class));
        rules.checkCycles(read(Profile.class, Catalog.class, World.class));
    }

    @Test
    void findsCycle() {
        assertFindsCycle(Set.of("files.Storage -> server.Server", "server -> files"), Storage.class, Server.class);
    }

    @Test
    void findsCycleOfSeveralPackages() {
        assertFindsCycle(
                Set.of(
                        "model.ProfileWithCatalog -> download.Catalog",
                        "download.Catalog -> worlds.World",
                        "worlds -> model"
                ),
                Profile.class,
                ProfileWithCatalog.class,
                Catalog.class,
                World.class
        );
    }

    @Test
    void findsInterfaceInCore() {
        assertFindsCycle(
                Set.of("files.FileWithWindow -> ui.Window", "ui -> files"),
                FileWithWindow.class,
                Window.class
        );
    }

    @Test
    void findsAllClassesInWrongDirection() {
        assertFindsCycle(
                Set.of("files.NewStorage -> server.Server", "files.Storage -> server.Server", "server -> files"),
                Storage.class,
                NewStorage.Entry.class,
                Server.class
        );
    }

    /**
     * One dependency in the wrong direction can close several cycles.
     */
    @Test
    void findsAllWaysBack() {
        assertFindsCycle(
                Set.of("files.Storage -> server.Server", "server -> files", "server -> worlds", "worlds -> files"),
                Storage.class,
                Server.class,
                ServerWithWorld.class,
                WorldWithFiles.class
        );
    }

    @Test
    void findsPackageWithoutPlaceInOrder() {
        String message = failure(Profile.class, Tool.class);
        assertTrue(message.contains("ArchitectureRules.ORDER: [unknown]"), message);
    }

    @Test
    void listsAllClassesOfCycles() {
        assertEquals(
                """
                        files -> server (wrong direction)
                          files.NewStorage -> server.Server
                          files.Storage -> server.Server
                        server -> files
                          server.Server -> files.StorageWithoutServer
                        """,
                rules.inventory(read(Storage.class, NewStorage.Entry.class, Server.class, World.class))
        );
    }

    private void assertFindsJavaFx(Class<?> origin, String target) {
        ArchRule rule = rules.onlyInterfaceUsesJavaFx();
        String message = assertThrows(AssertionError.class, () -> rule.check(read(origin))).getMessage();
        assertTrue(message.contains(origin.getName()), message);
        assertTrue(message.contains(target), message);
        assertTrue(message.contains("docs/development.md"), message);
    }

    private void assertFindsCycle(Set<String> expected, Class<?>... types) {
        String message = failure(types);
        assertTrue(message.contains("These dependencies are part of a cycle"), message);
        assertTrue(message.contains("docs/development.md"), message);
        assertEquals(
                expected,
                Set.copyOf(message.lines()
                        .filter(line -> line.startsWith("  "))
                        .map(String::strip)
                        .toList())
        );
    }

    private String failure(Class<?>... types) {
        return assertThrows(AssertionError.class, () -> rules.checkCycles(read(types))).getMessage();
    }

    private static JavaClasses read(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }
}
