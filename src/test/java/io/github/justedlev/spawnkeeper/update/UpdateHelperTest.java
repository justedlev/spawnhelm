package io.github.justedlev.spawnkeeper.update;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real scripts, with small scripts in the place of the installer and the application.
 */
@Timeout(60)
class UpdateHelperTest {

    @TempDir
    Path temporary;

    private Path script(String name, String content) throws Exception {
        Path file = Files.createDirectories(temporary.resolve("My folder")).resolve(name);
        Files.writeString(file, content);
        file.toFile().setExecutable(true);
        return file;
    }

    private Path download() throws Exception {
        Path file = Files.createDirectory(temporary.resolve("my download")).resolve("file");
        return Files.writeString(file, "installer");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void installsAndStartsOnLinux() throws Exception {
        Path log = temporary.resolve("log");
        Path download = download();
        Path installer = script("install", "#!/bin/sh\ncat \"$2\" >> \"$1\"\nexit 126\n");
        Path launcher = script(
                "Spawnkeeper", "#!/bin/sh\necho \" $SPAWNKEEPER_UPDATE $SPAWNKEEPER_UPDATE_CODE"
                        + " $SPAWNKEEPER_UPDATE_FILE$SPAWNKEEPER_UPDATE_PROCESS\" >> '" + log + "'\n"
        );
        Process application = new ProcessBuilder("sleep", "60").start();
        try {
            Process helper = UpdateHelper.create(
                    false, application.pid(), launcher, "1.3.0", download,
                    List.of(installer.toString(), log.toString(), download.toString())
            ).start();
            // It must wait until the application has ended.
            assertFalse(helper.waitFor(1, TimeUnit.SECONDS));
            assertFalse(Files.exists(log));
            application.destroyForcibly().waitFor();
            assertEquals(0, helper.waitFor());
        } finally {
            application.destroyForcibly();
        }
        assertEquals("installer 1.3.0 126 \n", Files.readString(log));
        assertFalse(Files.exists(download.getParent()));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void onlyStartsPortableVersionOnLinux() throws Exception {
        Path log = temporary.resolve("log");
        Path launcher = script(
                "Spawnkeeper", "#!/bin/sh\necho \"$SPAWNKEEPER_UPDATE $SPAWNKEEPER_UPDATE_CODE\" >> '" + log + "'\n");
        Process ended = new ProcessBuilder("true").start();
        ended.waitFor();
        assertEquals(
                0, UpdateHelper.create(false, ended.pid(), launcher, "1.3.0", null, List.of()).start().waitFor());
        assertEquals("1.3.0 \n", Files.readString(log));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void installsAndStartsOnWindows() throws Exception {
        Path log = temporary.resolve("log");
        Path download = Files.createDirectory(temporary.resolve("my download")).resolve("setup.cmd");
        Files.writeString(download, "@echo installer %1 %2>>\"" + log + "\"\r\n@exit 126\r\n");
        Path launcher = script(
                "Spawnkeeper.cmd",
                "@echo %SPAWNKEEPER_UPDATE% %SPAWNKEEPER_UPDATE_CODE%>>\"" + log + "\"\r\n@exit\r\n"
        );
        Process ended = new ProcessBuilder("cmd", "/c", "exit").start();
        ended.waitFor();
        Process helper =
                UpdateHelper.create(true, ended.pid(), launcher, "1.3.0", download, List.of()).start();
        assertEquals(0, helper.waitFor());
        // The helper does not wait for the application.
        while (!Files.exists(log) || Files.readAllLines(log).size() < 2) {
            Thread.sleep(50);
        }
        assertEquals(List.of("installer /passive /norestart", "1.3.0 126"), Files.readAllLines(log));
        assertFalse(Files.exists(download.getParent()));
    }

    @Test
    void windowsScriptIsOneArgument() {
        List<String> command =
                UpdateHelper.create(true, 1, Path.of("Spawnkeeper.exe"), "1.3.0", null, List.of()).command();
        assertFalse(command.getLast().contains("\""));
        assertTrue(command.getFirst().endsWith("powershell.exe"));
    }
}
