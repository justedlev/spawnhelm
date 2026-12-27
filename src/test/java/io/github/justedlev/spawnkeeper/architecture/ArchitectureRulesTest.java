package io.github.justedlev.spawnkeeper.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import io.github.justedlev.spawnkeeper.architecture.sample.ApplicationRuntime;
import io.github.justedlev.spawnkeeper.architecture.sample.Configuration;
import io.github.justedlev.spawnkeeper.architecture.sample.SpawnkeeperApplication;
import io.github.justedlev.spawnkeeper.architecture.sample.download.Catalog;
import io.github.justedlev.spawnkeeper.architecture.sample.files.FileWithColor;
import io.github.justedlev.spawnkeeper.architecture.sample.files.FileWithConfiguration;
import io.github.justedlev.spawnkeeper.architecture.sample.files.FileWithRuntime;
import io.github.justedlev.spawnkeeper.architecture.sample.files.FileWithWindow;
import io.github.justedlev.spawnkeeper.architecture.sample.files.NewStorage;
import io.github.justedlev.spawnkeeper.architecture.sample.files.Storage;
import io.github.justedlev.spawnkeeper.architecture.sample.files.StorageWithoutServer;
import io.github.justedlev.spawnkeeper.architecture.sample.model.Profile;
import io.github.justedlev.spawnkeeper.architecture.sample.model.ProfileWithCatalog;
import io.github.justedlev.spawnkeeper.architecture.sample.server.Server;
import io.github.justedlev.spawnkeeper.architecture.sample.ui.Window;
import io.github.justedlev.spawnkeeper.architecture.sample.unknown.Tool;
import io.github.justedlev.spawnkeeper.architecture.sample.worlds.World;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shows with the classes in {@code sample} that the rules find violations, and that they say where.
 */
class ArchitectureRulesTest {

    private final ArchitectureRules rules = new ArchitectureRules(Profile.class.getPackageName().replace(".model", ""));

    @Test
    void findsJavaFxOutsideInterface() {
        ArchRule rule = rules.onlyInterfaceUsesJavaFx();
        rule.check(read(SpawnkeeperApplication.class, Window.class, Profile.class));
        assertFails(rule, FileWithColor.class, "javafx.scene.paint.Color");
    }

    @Test
    void findsInterfaceInCore() {
        ArchRule rule = rules.onlyStartUsesInterface();
        rule.check(read(SpawnkeeperApplication.class, Window.class, Profile.class));
        assertFails(rule, FileWithWindow.class, Window.class.getName());
    }

    @Test
    void findsStartInCore() {
        ArchRule rule = rules.coreDoesNotUseStart();
        rule.check(read(SpawnkeeperApplication.class, Window.class, Profile.class));
        assertFails(rule, FileWithConfiguration.class, Configuration.class.getName());
        assertFails(rule, FileWithRuntime.class, ApplicationRuntime.class.getName());
    }

    @Test
    void findsAllClassesInWrongDirection() {
        // Against the order, but the server does not use files.
        rules.checkCycles(read(Storage.class));
        rules.checkCycles(read(StorageWithoutServer.class, Server.class));
        String message = cycles(Storage.class, NewStorage.Entry.class, Server.class);
        assertTrue(
                message.contains(":\n  files.NewStorage -> server.Server\n  files.Storage -> server.Server\nThe class"),
                message
        );
        assertFalse(message.contains("server.Server ->"), message);
        assertTrue(message.contains("docs/development.md"), message);
    }

    @Test
    void findsCycleOfSeveralPackages() {
        // Against the order, but without a cycle.
        rules.checkCycles(read(Profile.class, Catalog.class, World.class));
        String message = cycles(Profile.class, ProfileWithCatalog.class, Catalog.class, World.class);
        assertTrue(message.contains("model.ProfileWithCatalog -> download.Catalog"), message);
        assertTrue(message.contains("download.Catalog -> worlds.World"), message);
        assertFalse(message.contains("worlds.World ->"), message);
    }

    @Test
    void findsPackageWithoutPlaceInOrder() {
        String message = cycles(Profile.class, Tool.class);
        assertTrue(message.contains("[unknown]"), message);
    }

    private static JavaClasses read(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }

    private static void assertFails(ArchRule rule, Class<?> origin, String target) {
        String message = assertThrows(AssertionError.class, () -> rule.check(read(origin))).getMessage();
        assertTrue(message.contains(origin.getName()), message);
        assertTrue(message.contains(target), message);
        assertTrue(message.contains("docs/development.md"), message);
    }

    private String cycles(Class<?>... types) {
        return assertThrows(AssertionError.class, () -> rules.checkCycles(read(types))).getMessage();
    }
}
