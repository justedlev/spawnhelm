package io.github.justedlev.spawnhelm.files;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.server.LaunchCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ForgeFilesTest {

    private static final String FORGE = "net/minecraftforge/forge/1.20.1-47.4.32";
    private static final String FORGE_WITH_SHIM = "net/minecraftforge/forge/1.21.1-52.1.22";
    private static final String EARLY_NEOFORGE = "net/neoforged/forge/1.20.1-47.1.106";
    private static final String NEOFORGE = "net/neoforged/neoforge/21.1.268";

    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(strings = {FORGE, FORGE_WITH_SHIM, EARLY_NEOFORGE, NEOFORGE})
    void findsArgumentFilesOfBothSystems(String version) throws Exception {
        install(directory, version);
        for (String script : ForgeFiles.RUN_SCRIPTS) {
            assertEquals("libraries/" + version + "/unix_args.txt", ForgeFiles.argumentFile(directory, script, false));
            assertEquals("libraries/" + version + "/win_args.txt", ForgeFiles.argumentFile(directory, script, true));
        }
    }

    @Test
    void startsTheVersionInstalledLast() throws Exception {
        install(directory, FORGE);
        Files.writeString(directory.resolve("user_jvm_args.txt"), "-XX:+UseZGC\n");
        install(directory, FORGE_WITH_SHIM);
        assertEquals(
                "libraries/" + FORGE_WITH_SHIM + "/unix_args.txt",
                ForgeFiles.argumentFile(directory, "run.sh", false)
        );
        assertTrue(Files.exists(directory.resolve("libraries/" + FORGE + "/unix_args.txt")));
    }

    @Test
    void readsEditedScripts() throws Exception {
        install(directory, FORGE);
        install(directory, NEOFORGE);
        Files.writeString(
                directory.resolve("run.sh"),
                "#java @libraries/" + FORGE + "/unix_args.txt\n"
                        + "/opt/java -Xmx9G @\"libraries/" + NEOFORGE + "/unix_args.txt\" nogui # caf\u00E9\n"
        );
        assertEquals("libraries/" + NEOFORGE + "/unix_args.txt", ForgeFiles.argumentFile(directory, "run.sh", false));
        Files.writeString(
                directory.resolve("run.bat"),
                "@REM java @libraries/" + FORGE + "/win_args.txt\r\n"
                        + "java @libraries\\" + NEOFORGE.replace('/', '\\') + "\\win_args.txt %*\r\n"
        );
        assertEquals("libraries/" + NEOFORGE + "/win_args.txt", ForgeFiles.argumentFile(directory, "run.bat", true));
    }

    @Test
    void choosesTheFileToStart() throws Exception {
        Path vanilla = Files.createFile(directory.resolve("server.jar"));
        Path old = Files.createFile(directory.resolve("forge-1.16.5-36.2.42.jar"));
        Path installer = Files.createFile(directory.resolve("forge-1.21.1-52.1.22-installer.jar"));
        assertEquals(installer, ForgeFiles.serverFile(installer));

        install(directory, FORGE_WITH_SHIM);
        assertEquals(vanilla, ForgeFiles.serverFile(vanilla));
        assertEquals(old, ForgeFiles.serverFile(old));
        Path script = directory.resolve("run.sh");
        assertEquals(directory.resolve("run.bat"), ForgeFiles.serverFile(directory.resolve("run.bat")));
        assertEquals(script, ForgeFiles.serverFile(installer));
        assertEquals(script, ForgeFiles.serverFile(directory.resolve("forge-1.21.1-52.1.22-shim.jar")));
    }

    @Test
    void explainsFilesThatCannotStart() throws Exception {
        Path script = Files.writeString(directory.resolve("run.sh"), "java -jar paper.jar\n");
        assertEquals(
                "error.forge.script",
                assertThrows(UserException.class, () -> ForgeFiles.serverFile(script)).key()
        );
        assertEquals(
                "error.forge.script",
                assertThrows(UserException.class, () -> LaunchCommand.of(profile("run.sh", "", ""))).key()
        );
        install(directory, FORGE);
        Files.delete(directory.resolve("libraries/" + FORGE + "/win_args.txt"));
        assertEquals(
                "error.forge.incomplete",
                assertThrows(UserException.class, () -> LaunchCommand.of(profile("run.sh", "", ""), true)).key()
        );
    }

    @Test
    void placesSettingsBetweenTheArgumentFiles() throws Exception {
        install(directory, NEOFORGE);
        List<String> command = LaunchCommand.of(profile("run.bat", "-XX:+UseZGC", "--port 1"), false);
        assertEquals("@user_jvm_args.txt", command.get(1));
        assertEquals(List.of("-Xms512M", "-Xmx600M"), command.subList(2, 4));
        assertEquals(
                List.of("-XX:+UseZGC", "@libraries/" + NEOFORGE + "/unix_args.txt", "nogui", "--port", "1"),
                command.subList(command.size() - 5, command.size())
        );
        assertFalse(command.contains("-jar"));

        // Java refuses to start if an argument file does not exist.
        Files.delete(directory.resolve("user_jvm_args.txt"));
        assertEquals("-Xms512M", LaunchCommand.of(profile("run.sh", "", "")).get(1));
    }

    private ServerProfile profile(String file, String javaArguments, String serverArguments) {
        return new ServerProfile(
                "id",
                "A",
                directory.toString(),
                file,
                512,
                600,
                "",
                javaArguments,
                serverArguments,
                false,
                false,
                false
        );
    }

    /**
     * Creates the files that the official installers create, except the game and its libraries.
     */
    public static void install(Path directory, String version) throws IOException {
        Path files = Files.createDirectories(directory.resolve("libraries").resolve(version));
        Files.writeString(files.resolve("unix_args.txt"), "-DlibraryDirectory=libraries\n");
        Files.writeString(files.resolve("win_args.txt"), "-DlibraryDirectory=libraries\n");
        Files.writeString(
                directory.resolve("run.sh"),
                """
                        #!/usr/bin/env sh
                        # Add custom JVM arguments to the user_jvm_args.txt
                        java @user_jvm_args.txt @libraries/%s/unix_args.txt "$@"
                        """.formatted(version)
        );
        Files.writeString(
                directory.resolve("run.bat"),
                """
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
