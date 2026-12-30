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

    /**
     * The only cycle of {@link Storage} and {@link Server}.
     */
    private static final Set<String> KNOWN = Set.of("files.Storage -> server.Server", "server -> files");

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
        rules.checkCycles(read(Storage.class), Set.of());
        rules.checkCycles(read(StorageWithoutServer.class, Server.class), Set.of());
        rules.checkCycles(read(Profile.class, Catalog.class, World.class), Set.of());
    }

    @Test
    void findsNewCycle() {
        assertAdded(Set.of(), KNOWN, Storage.class, Server.class);
    }

    @Test
    void findsNewCycleOfSeveralPackages() {
        assertAdded(
                Set.of(),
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
        assertAdded(
                Set.of(),
                Set.of("files.FileWithWindow -> ui.Window", "ui -> files"),
                FileWithWindow.class,
                Window.class
        );
    }

    @Test
    void allowsKnownCycle() {
        rules.checkCycles(read(Storage.class, Server.class), KNOWN);
    }

    @Test
    void findsNewClassInKnownCycle() {
        assertAdded(
                KNOWN,
                Set.of("files.NewStorage -> server.Server"),
                Storage.class,
                NewStorage.Entry.class,
                Server.class
        );
    }

    /**
     * The only dependency in the wrong direction is already known, but it now closes a second cycle.
     */
    @Test
    void findsNewCycleWithKnownDependency() {
        assertAdded(
                KNOWN,
                Set.of("server -> worlds", "worlds -> files"),
                Storage.class,
                Server.class,
                ServerWithWorld.class,
                WorldWithFiles.class
        );
    }

    @Test
    void findsUnusedAllowance() {
        // The dependency is gone.
        assertUnused(StorageWithoutServer.class, Server.class);
        // The dependency remains, but the server does not use files anymore.
        assertUnused(Storage.class);
    }

    @Test
    void findsPackageWithoutPlaceInOrder() {
        String message = failure(Set.of(), Profile.class, Tool.class);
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

    private void assertAdded(Set<String> allowed, Set<String> expected, Class<?>... types) {
        assertLines("These dependencies are part of a new cycle", expected, failure(allowed, types));
    }

    private void assertUnused(Class<?>... types) {
        assertLines("Remove them from ArchitectureTest", KNOWN, failure(KNOWN, types));
    }

    private static void assertLines(String problem, Set<String> expected, String message) {
        assertTrue(message.contains(problem), message);
        assertTrue(message.contains("docs/development.md"), message);
        assertEquals(
                expected,
                Set.copyOf(message.lines()
                        .filter(line -> line.startsWith("  "))
                        .map(String::strip)
                        .toList())
        );
    }

    private String failure(Set<String> allowed, Class<?>... types) {
        return assertThrows(AssertionError.class, () -> rules.checkCycles(read(types), allowed)).getMessage();
    }

    private static JavaClasses read(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }
}
