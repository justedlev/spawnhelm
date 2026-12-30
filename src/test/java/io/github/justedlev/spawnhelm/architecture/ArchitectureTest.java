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
    void packagesHaveNoCycles() throws IOException {
        // For the developer, also if the check fails: all classes that connect the packages of the cycles.
        Path report = Files.createDirectories(Path.of("target")).resolve("package-cycles.txt");
        Files.writeString(report, rules.inventory(classes));
        rules.checkCycles(classes);
    }
}
