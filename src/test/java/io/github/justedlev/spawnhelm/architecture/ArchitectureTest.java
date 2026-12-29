package io.github.justedlev.spawnhelm.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.justedlev.spawnhelm.SpawnhelmApplication;
import io.github.justedlev.spawnhelm.UserException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
    private static final Set<String> WRONG_DIRECTION = Set.of(
            // Checks the configured name of the log file.
            "Configuration -> files.LogFileName",
            // Reads the memory of a Forge server from its files when the server is added.
            "model.ServerProfile -> files.ForgeFiles",
            // Writes the command that starts the server into a script.
            "files.StartScript -> server.LaunchCommand",
            // Only ask for the operating system or the Java of this application.
            "download.Installation -> server.LaunchCommand",
            "download.MavenInstallers -> server.LaunchCommand",
            "worlds.WorldLock -> server.LaunchCommand",
            // Copies mods while the server is stopped.
            "mods.local.ModCopy -> server.Server"
    );
    /**
     * The packages that lead back to {@link #WRONG_DIRECTION} and so complete the known cycles. These dependencies go
     * in the right direction. They leave this list when the wrong ones are gone.
     */
    private static final Set<String> WAYS_BACK = Set.of(
            "files -> Configuration",
            "files -> model",
            "download -> Configuration",
            "download -> model",
            "download -> files",
            "mods.local -> model",
            "mods.local -> files",
            "worlds -> download",
            "worlds -> mods.local",
            "server -> Configuration",
            "server -> model",
            "server -> files",
            "server -> download",
            "server -> mods.local",
            "server -> worlds"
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
        assertTrue(classes.get(SpawnhelmApplication.class).getDirectDependenciesFromSelf().stream()
                .anyMatch(dependency -> dependency.getTargetClass().getPackageName().equals("javafx.application")));
    }

    @Test
    void onlyInterfaceUsesJavaFx() {
        rules.onlyInterfaceUsesJavaFx().check(classes);
    }

    @Test
    void packagesHaveNoNewCycles() throws IOException {
        // For the developer, also if the check fails: all classes that connect the packages of the cycles.
        Path report = Files.createDirectories(Path.of("target")).resolve("package-cycles.txt");
        Files.writeString(report, rules.inventory(classes));
        rules.checkCycles(
                classes,
                Stream.of(WRONG_DIRECTION, WAYS_BACK).flatMap(Set::stream).collect(Collectors.toSet())
        );
    }
}
