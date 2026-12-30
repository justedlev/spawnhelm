package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.ForgeFiles;
import io.github.justedlev.spawnhelm.files.ForgeFilesTest;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartScriptTest {

    private static final String FORGE = "net/minecraftforge/forge/1.20.1-47.4.32";
    private static final String NEOFORGE = "net/neoforged/neoforge/21.1.268";

    @TempDir
    Path directory;

    @Test
    void quotesStartScripts() throws Exception {
        ServerProfile profile = new ServerProfile(
                "id",
                "A",
                "/srv/it's 100%",
                "my server.jar",
                1024,
                2048,
                "/opt/java",
                "",
                "",
                false,
                true,
                false
        );
        String shell = StartScript.shell(profile);
        assertTrue(shell.contains("cd '/srv/it'\\''s 100%' || exit 1\n"), shell);
        assertTrue(shell.contains("'-jar' 'my server.jar' 'nogui'"), shell);
        String batch = StartScript.batch(profile);
        assertTrue(batch.contains("cd /d \"/srv/it's 100%%\"\r\n"), batch);
        assertTrue(batch.contains("\"-Xmx2048M\""), batch);
    }

    @Test
    void quotesCustomArgumentsInScripts() throws Exception {
        ServerProfile profile = new ServerProfile(
                "id",
                "A",
                "/srv",
                "a.jar",
                1024,
                2048,
                "/opt/java",
                "\"-Da=b & calc\" -Db=%PATH% \"-Dc=C:\\my dir\\\\\"",
                "it's;$(id)`id` |more >x ^&",
                false,
                false,
                false
        );
        String shell = StartScript.shell(profile);
        assertTrue(
                shell.endsWith(" '-Da=b & calc' '-Db=%PATH%' '-Dc=C:\\my dir\\\\' '-jar' 'a.jar' 'nogui'"
                        + " 'it'\\''s;$(id)`id`' '|more' '>x' '^&'\n"),
                shell
        );
        String batch = StartScript.batch(profile);
        assertTrue(
                batch.endsWith(" \"-Da=b & calc\" \"-Db=%%PATH%%\" \"-Dc=C:\\my dir\\\\\\\\\" \"-jar\" \"a.jar\""
                        + " \"nogui\" \"it's;$(id)`id`\" \"|more\" \">x\" \"^&\"\r\npause\r\n"),
                batch
        );
    }

    @Test
    void doesNotWriteScriptWithInvalidArguments() {
        ServerProfile profile = new ServerProfile(
                "id",
                "A",
                "/srv",
                "a.jar",
                1024,
                2048,
                "",
                "",
                "\"a\ncalc\"",
                false,
                false,
                false
        );
        Path file = directory.resolve("start.cmd");
        assertThrows(UserException.class, () -> StartScript.write(profile, file));
        assertFalse(Files.exists(file));
    }

    /**
     * Runs the script with the scripting language of this system and compares what Java received.
     */
    @Test
    void scriptPassesArgumentsUnchanged() throws Exception {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        ServerProfile created = ServerProfile.create("A", ArgumentPrinter.createJar(directory));
        ServerProfile profile = new ServerProfile(
                "id",
                "A",
                created.directory(),
                created.jarName(),
                512,
                512,
                "",
                "\"-Dprinted=a & echo b\\\" -Dother=1",
                "it's $(id) `id` %PATH% $HOME ; & | > < ^ ! C:\\dir\\ \"two words\\\" \"\" * end",
                false,
                false,
                false
        );
        Path script = directory.resolve(windows ? "start.cmd" : "start.sh");
        StartScript.write(profile, script);
        ProcessBuilder builder = windows
                ? new ProcessBuilder("cmd.exe", "/c", script.toString())
                : new ProcessBuilder("sh", script.toString());
        Path output = directory.resolve("output.txt");
        Process process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        // Ends the "pause" command of the batch file.
        process.getOutputStream().close();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        List<String> printed = Files.readAllLines(output).stream().filter(line -> line.startsWith("[")).toList();
        assertEquals(
                List.of(
                        "[a & echo b\\]",
                        "[nogui]",
                        "[it's]",
                        "[$(id)]",
                        "[`id`]",
                        "[%PATH%]",
                        "[$HOME]",
                        "[;]",
                        "[&]",
                        "[|]",
                        "[>]",
                        "[<]",
                        "[^]",
                        "[!]",
                        "[C:\\dir\\]",
                        "[two words\\]",
                        "[]",
                        "[*]",
                        "[end]"
                ),
                printed
        );
    }

    @Test
    void replacingTheRunScriptWithAStartScriptKeepsItRecognizable() throws Exception {
        ForgeFilesTest.install(directory, NEOFORGE);
        for (String script : ForgeFiles.RUN_SCRIPTS) {
            StartScript.write(profile("run.sh", "", ""), directory.resolve(script));
            assertEquals("libraries/" + NEOFORGE + "/unix_args.txt", ForgeFiles.argumentFile(directory, script, false));
        }
    }

    @Test
    void scriptsUseTheFileOfTheirSystem() throws Exception {
        ForgeFilesTest.install(directory, FORGE);
        ServerProfile profile = profile("run.sh", "", "");
        assertTrue(StartScript.shell(profile).endsWith(" '@libraries/" + FORGE + "/unix_args.txt' 'nogui'\n"));
        assertTrue(StartScript.batch(profile)
                .endsWith(" \"@libraries/" + FORGE + "/win_args.txt\" \"nogui\"\r\npause\r\n"));
    }

    /**
     * Runs the start script of this system with a real Java, which reads both argument files.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                    "-Dother=1 -jar printer.jar",
                    "-Dother=1\n-classpath\nprinter.jar\nio.github.justedlev.spawnhelm.server.ArgumentPrinter\n"
                            + "--fml.mcVersion 1.20.1\n"}
    )
    void javaReadsTheArgumentFiles(String arguments, @TempDir Path parent) throws Exception {
        Path server = Files.createDirectories(parent.resolve("my server"));
        ForgeFilesTest.install(server, FORGE);
        ArgumentPrinter.createJar(server);
        for (String file : List.of("unix_args.txt", "win_args.txt")) {
            Files.writeString(server.resolve("libraries/" + FORGE).resolve(file), arguments);
        }
        Files.writeString(server.resolve("user_jvm_args.txt"), "# -Dprinted=no\n-Dprinted=file\n-Xmx1T\n");
        ServerProfile created = ServerProfile.create("A", server.resolve("run.sh"));
        ServerProfile profile = new ServerProfile(
                "id",
                "A",
                created.directory(),
                created.jarName(),
                512,
                512,
                "",
                "",
                "--port 1",
                false,
                false,
                false
        );

        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path script = server.resolve(windows ? "start.cmd" : "start.sh");
        StartScript.write(profile, script);
        ProcessBuilder builder = windows
                ? new ProcessBuilder("cmd.exe", "/c", script.toString())
                : new ProcessBuilder("sh", script.toString());
        Path output = parent.resolve("output.txt");
        Process process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        // Ends the "pause" command of the batch file.
        process.getOutputStream().close();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        List<String> printed = Files.readAllLines(output).stream().filter(line -> line.startsWith("[")).toList();
        List<String> expected = arguments.contains("--fml")
                ? List.of("[file]", "[--fml.mcVersion]", "[1.20.1]", "[nogui]", "[--port]", "[1]")
                : List.of("[file]", "[nogui]", "[--port]", "[1]");
        assertEquals(expected, printed);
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
}
