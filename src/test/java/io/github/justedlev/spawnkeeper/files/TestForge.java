package io.github.justedlev.spawnkeeper.files;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Imitates an installed Forge or NeoForge server.
 */
public final class TestForge {

    private TestForge() {
    }

    /**
     * Creates the files that the official installers create, except the game and its libraries.
     */
    public static void install(Path directory, String version) throws IOException {
        Path files = Files.createDirectories(directory.resolve("libraries").resolve(version));
        Files.writeString(files.resolve("unix_args.txt"), "-DlibraryDirectory=libraries\n");
        Files.writeString(files.resolve("win_args.txt"), "-DlibraryDirectory=libraries\n");
        Files.writeString(
                directory.resolve("run.sh"), """
                        #!/usr/bin/env sh
                        # Add custom JVM arguments to the user_jvm_args.txt
                        java @user_jvm_args.txt @libraries/%s/unix_args.txt "$@"
                        """.formatted(version)
        );
        Files.writeString(
                directory.resolve("run.bat"), """
                        @echo off
                        REM Add custom JVM arguments to the user_jvm_args.txt
                        java @user_jvm_args.txt @libraries/%s/win_args.txt %%*
                        pause
                        """.formatted(version).replace("\n", "\r\n")
        );
        Path user = directory.resolve("user_jvm_args.txt");
        if (Files.notExists(user)) {
            Files.writeString(user, "# Uncomment the next line to set it.\n# -Xmx4G\n");
        }
    }
}
