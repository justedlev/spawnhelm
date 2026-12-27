package io.github.justedlev.spawnkeeper.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import lombok.RequiredArgsConstructor;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules for the dependencies between the parts of the application. A part is a package, or one of three parts of the
 * root package: {@code UserException} is used by everything, {@code Configuration} combines the settings of the
 * packages, and all other classes start the application.
 *
 * <p>Nested classes count as the class of their file, because that is what a developer changes.
 */
@RequiredArgsConstructor
final class ArchitectureRules {

    /**
     * The parts from the lowest to the highest one. A part should only use those before it.
     */
    static final List<String> ORDER = List.of(
            "UserException", "model", "files", "download", "mods.local", "worlds", "server", "mods.catalog", "update",
            "Configuration", "ui", "start"
    );
    private static final String GUIDE = "\"Dependencies between packages\" in docs/development.md explains this rule";

    /**
     * The package that contains the parts, so that the rules can also be tested with small samples.
     */
    private final String root;

    ArchRule onlyInterfaceUsesJavaFx() {
        return noClasses()
                .that(describe(
                        "are neither in ui nor SpawnkeeperApplication",
                        type -> !part(type).equals("ui") && !name(type).equals("SpawnkeeperApplication")
                ))
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("javafx..", "com.sun.javafx..", "io.github.palexdev..")
                .because(GUIDE);
    }

    ArchRule onlyStartUsesInterface() {
        return noClasses()
                .that(areNotIn("ui", "start"))
                .should()
                .dependOnClassesThat(describe("are in ui", type -> isInside(type) && part(type).equals("ui")))
                .because(GUIDE);
    }

    ArchRule coreDoesNotUseStart() {
        return noClasses()
                .that(areNotIn("Configuration", "ui", "start"))
                .should()
                .dependOnClassesThat(describe(
                        "are Configuration or start the application",
                        type -> isInside(type) && Set.of("Configuration", "start").contains(part(type))
                ))
                .because(GUIDE);
    }

    /**
     * Fails if a cycle contains a dependency against {@link #ORDER} that is not allowed, or if an allowance is not
     * needed anymore. ArchUnit has a rule for cycles too, but it prints all dependencies of each cycle, and does not
     * say which ones go in the wrong direction.
     *
     * @param allowed the known dependencies, for example {@code files.StartScript -> server.LaunchCommand}
     */
    void checkCycles(JavaClasses classes, Set<String> allowed) {
        Set<String> unknown = parts(classes);
        ORDER.forEach(unknown::remove);
        assertTrue(unknown.isEmpty(), () -> "Add these packages to ArchitectureRules.ORDER: " + unknown + ". " + GUIDE);

        Set<String> found = wrongDependencies(classes);
        String added = lines(found, allowed);
        assertTrue(added.isEmpty(), () -> "These dependencies close a cycle between packages:" + added
                + "\nThe class on the left must not use the one on the right, because its package comes first in "
                + ORDER + ". " + GUIDE);
        String unused = lines(allowed, found);
        assertTrue(unused.isEmpty(), () -> "These dependencies are gone or no longer part of a cycle. Remove them from "
                + "ArchitectureTest.ALLOWED:" + unused + "\n" + GUIDE);
    }

    Set<String> parts(JavaClasses classes) {
        return classes.stream()
                .map(this::part)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * Every cycle contains at least one dependency against the order, so without them there are no cycles. Those that
     * close no cycle are fine: the order is only needed to decide which side of a cycle is wrong.
     */
    private Set<String> wrongDependencies(JavaClasses classes) {
        Set<Dependency> dependencies = classes.stream()
                .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
                .filter(dependency -> isInside(dependency.getTargetClass()))
                .map(dependency -> dependency(dependency.getOriginClass(), dependency.getTargetClass()))
                .filter(dependency -> !dependency.fromPart().equals(dependency.toPart()))
                .collect(Collectors.toSet());
        Map<String, Set<String>> used = dependencies.stream()
                .collect(Collectors.groupingBy(
                        Dependency::fromPart,
                        Collectors.mapping(Dependency::toPart, Collectors.toSet())
                ));
        return dependencies.stream()
                .filter(dependency -> ORDER.indexOf(dependency.fromPart()) < ORDER.indexOf(dependency.toPart()))
                .filter(dependency -> usedBy(dependency.toPart(), used).contains(dependency.fromPart()))
                .map(dependency -> dependency.from() + " -> " + dependency.to())
                .collect(Collectors.toSet());
    }

    /**
     * Returns everything that the part uses, directly or through other parts.
     */
    private static Set<String> usedBy(String part, Map<String, Set<String>> used) {
        Set<String> found = new HashSet<>();
        Set<String> next = Set.of(part);
        while (!next.isEmpty()) {
            next = next.stream()
                    .flatMap(current -> used.getOrDefault(current, Set.of()).stream())
                    .filter(Predicate.not(found::contains))
                    .collect(Collectors.toSet());
            found.addAll(next);
        }
        return found;
    }

    private static String lines(Set<String> dependencies, Set<String> without) {
        return dependencies.stream()
                .filter(Predicate.not(without::contains))
                .sorted()
                .map(dependency -> "\n  " + dependency)
                .collect(Collectors.joining());
    }

    private DescribedPredicate<JavaClass> areNotIn(String... parts) {
        return describe(
                "are not in " + String.join(", ", parts),
                type -> Stream.of(parts).noneMatch(part(type)::equals)
        );
    }

    private boolean isInside(JavaClass type) {
        return type.getBaseComponentType().getName().startsWith(root + ".");
    }

    /**
     * The name of the class without the root package, for example {@code mods.local.ModCopy}. The class must be inside
     * the root package.
     */
    private String name(JavaClass type) {
        return type.getBaseComponentType().getName().substring(root.length() + 1).replaceFirst("\\$.*", "");
    }

    private String part(JavaClass type) {
        String name = name(type);
        int end = name.lastIndexOf('.');
        if (end >= 0) {
            return name.substring(0, end);
        }
        // A new class in the root package belongs to the start, so no other package may use it.
        return Set.of("UserException", "Configuration").contains(name) ? name : "start";
    }

    private Dependency dependency(JavaClass from, JavaClass to) {
        return new Dependency(name(from), part(from), name(to), part(to));
    }

    private record Dependency(String from, String fromPart, String to, String toPart) {
    }
}
