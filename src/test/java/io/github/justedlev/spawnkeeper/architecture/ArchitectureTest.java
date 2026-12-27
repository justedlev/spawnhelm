package io.github.justedlev.spawnkeeper.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.justedlev.spawnkeeper.SpawnkeeperApplication;
import io.github.justedlev.spawnkeeper.UserException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the application with {@link ArchitectureRules}. All tests share one instance, so the classes are only read
 * once, and are not kept in memory for the tests of other classes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchitectureTest {

    private static final String ROOT = UserException.class.getPackageName();
    /**
     * The known dependencies in the wrong direction. Do not add new ones. See "Dependencies between packages" in
     * {@code docs/development.md} for how to remove them.
     */
    private static final Set<String> ALLOWED = Set.of(
            // Only ask for the operating system or the Java of this application.
            "files.AppStorage -> server.LaunchCommand",
            "download.Installation -> server.LaunchCommand",
            "download.MavenInstallers -> server.LaunchCommand",
            "worlds.WorldLock -> server.LaunchCommand",
            // Writes the command that starts the server into a script.
            "files.StartScript -> server.LaunchCommand",
            // Reads the memory of a Forge server from its files when the server is added.
            "model.ServerProfile -> files.ForgeFiles",
            // Copies mods while the server is stopped, and names the server in the log.
            "mods.local.ModCopy -> server.Server",
            "mods.local.ModCopy -> server.LogScope"
    );

    private final ArchitectureRules rules = new ArchitectureRules(ROOT);
    private final JavaClasses classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages(ROOT);

    /**
     * Otherwise the other tests could pass because they check nothing.
     */
    @Test
    void readsWholeApplicationWithoutTests() {
        assertEquals(Set.copyOf(ArchitectureRules.ORDER), rules.parts(classes));
        assertFalse(classes.contain(ArchitectureTest.class));
        assertTrue(classes.get(SpawnkeeperApplication.class).getDirectDependenciesFromSelf().stream()
                .anyMatch(dependency -> dependency.getTargetClass().getPackageName().equals("javafx.application")));
    }

    @Test
    void onlyInterfaceUsesJavaFx() {
        rules.onlyInterfaceUsesJavaFx().check(classes);
    }

    @Test
    void onlyStartUsesInterface() {
        rules.onlyStartUsesInterface().check(classes);
    }

    @Test
    void coreDoesNotUseStart() {
        rules.coreDoesNotUseStart().check(classes);
    }

    @Test
    void packagesHaveNoNewCycles() {
        rules.checkCycles(classes, ALLOWED);
    }
}
