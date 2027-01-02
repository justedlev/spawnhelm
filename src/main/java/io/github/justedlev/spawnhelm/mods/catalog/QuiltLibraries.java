package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.mods.local.Loader;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.Map;
import java.util.Optional;

/**
 * Libraries of Quilt that contain a library of Fabric under the same id. Mods for Fabric work with either of them, but
 * Quilt does not start if both are there. Mods made only for Quilt can need the one of Quilt.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class QuiltLibraries {

    /**
     * These four are the project ids on Modrinth.
     */
    static final String FABRIC_API = "P7dR8mSH";
    static final String QUILTED_FABRIC_API = "qvIfYCYJ";
    static final String FABRIC_KOTLIN = "Ha28R6CL";
    static final String QUILT_KOTLIN = "lwVhp9o5";

    /**
     * The ids on CurseForge of the libraries above.
     */
    private static final Map<String, String> ON_CURSEFORGE = Map.of(
            "306612",
            FABRIC_API,
            "634179",
            QUILTED_FABRIC_API,
            "308769",
            FABRIC_KOTLIN,
            "720410",
            QUILT_KOTLIN
    );
    /**
     * The libraries of Quilt, with those that they contain.
     */
    private static final Map<String, String> CONTAINED =
            Map.of(QUILTED_FABRIC_API, FABRIC_API, QUILT_KOTLIN, FABRIC_KOTLIN);

    /**
     * Returns the id on Modrinth if the project is one of the libraries, also if it comes from another source.
     */
    private static Optional<String> library(ModId project) {
        return switch (project.source()) {
            case MODRINTH -> Optional.of(project.value())
                    .filter(id -> CONTAINED.containsKey(id) || CONTAINED.containsValue(id));
            case CURSEFORGE -> Optional.ofNullable(ON_CURSEFORGE.get(project.value()));
        };
    }

    /**
     * Whether both are the same one of these libraries.
     */
    static boolean isSame(ModId project, ModId other) {
        return library(project).filter(id -> library(other).filter(id::equals).isPresent()).isPresent();
    }

    /**
     * Whether the project takes the place of the other one on this server.
     */
    static boolean replaces(ModTarget target, ModId project, ModId other) {
        return target.loader() == Loader.QUILT && other != null && library(project)
                .map(CONTAINED::get)
                .filter(contained -> library(other).filter(contained::equals).isPresent())
                .isPresent();
    }

    /**
     * Whether the server does not start with both projects.
     */
    static boolean exclude(ModTarget target, ModId project, ModId other) {
        return replaces(target, project, other) || replaces(target, other, project);
    }
}
