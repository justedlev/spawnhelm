package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.files.LocalSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real scripts, with another process in the place of Spawnhelm.
 */
@Timeout(90)
class RelaunchTest {

    private static final String LAUNCHER = LocalSystem.isWindows() ? "Spawnhelm.cmd" : "Spawnhelm";

    @TempDir
    Path temporary;

    private Path folder;
    private Path launcher;
    private Process app;

    @BeforeEach
    void setUp() throws Exception {
        // Characters that would have a meaning in a script.
        folder = temporary.resolve("a b $x 'c' & [d];");
        launcher = Programs.create(folder.resolve("bin"), LAUNCHER, 0);
        app = Programs.startApplication();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        app.destroyForcibly().waitFor();
    }

    private Relaunch relaunch() throws Exception {
        return LocalSystem.isWindows()
                ? Relaunch.onWindows(app.pid(), launcher, folder, null, "1.0.0")
                : Relaunch.onLinux(app.pid(), launcher, List.of(), () -> false);
    }

    @Test
    void startsAgainOnlyAfterTheEnd() throws Exception {
        relaunch();
        Thread.sleep(500);
        assertNull(Programs.arguments(launcher));
        app.destroyForcibly().waitFor();
        assertEquals("", Programs.awaitArguments(launcher));
    }

    @Test
    void canceledProcessStartsNothing() throws Exception {
        Relaunch relaunch = relaunch();
        relaunch.cancel();
        app.destroyForcibly().waitFor();
        Thread.sleep(1500);
        assertNull(Programs.arguments(launcher));
    }

    /**
     * Spawnhelm starts again in both cases, and shows the failure.
     */
    @ParameterizedTest
    @CsvSource({"0,''", "3010,''", "1602,--update-failed 1.0.0", "1,--update-failed 1.0.0"})
    @EnabledOnOs(OS.WINDOWS)
    void installsAfterTheEndOnWindows(int exitCode, String arguments) throws Exception {
        // The download is deleted afterwards, but the result of the installer has to stay.
        Path download = Files.createDirectories(temporary.resolve("down load"));
        Path installer = Files.writeString(
                download.resolve("setup.cmd"),
                "@echo off\r\n(echo %*)> \"%~dp0..\\installed.txt\"\r\nexit /b " + exitCode + "\r\n"
        );
        Relaunch.onWindows(app.pid(), launcher, folder, installer, "1.0.0");
        Thread.sleep(500);
        assertFalse(Files.exists(temporary.resolve("installed.txt")));
        app.destroyForcibly().waitFor();
        assertEquals(arguments, Programs.awaitArguments(launcher));
        assertEquals("/passive /norestart", Files.readString(temporary.resolve("installed.txt")).strip());
        assertFalse(Files.exists(download));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void missingInstallerStartsOldVersion() throws Exception {
        Relaunch.onWindows(app.pid(), launcher, folder, temporary.resolve("gone/setup.exe"), "1.0.0");
        app.destroyForcibly().waitFor();
        assertEquals("--update-failed 1.0.0", Programs.awaitArguments(launcher));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void installsWhileRunningOnLinux() throws Exception {
        Path manager = Programs.create(folder, "manager", 0);
        Relaunch.onLinux(app.pid(), launcher, List.of(manager.toString(), "install", "$(touch x)"), () -> false);
        assertEquals("install $(touch x)", Programs.arguments(manager));
        assertNull(Programs.arguments(launcher));
        app.destroyForcibly().waitFor();
        assertEquals("", Programs.awaitArguments(launcher));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void failedInstallationStartsNothing() throws Exception {
        Path manager = Programs.create(folder, "manager", 7);
        Relaunch.InstallException failure = assertThrows(
                Relaunch.InstallException.class,
                () -> Relaunch.onLinux(app.pid(), launcher, List.of(manager.toString()), () -> false)
        );
        assertEquals(7, failure.exitCode);
        assertEquals("message of manager", failure.output);
        app.destroyForcibly().waitFor();
        Thread.sleep(500);
        assertNull(Programs.arguments(launcher));
    }

    /**
     * This user cannot end a package manager that has administrator rights. It must not lose its output either, because
     * writing would end it then.
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void cancelingDoesNotInterruptPackageManager() throws Exception {
        Path script = Files.writeString(
                temporary.resolve("manager.sh"),
                """
                trap '' TERM
                touch "$1/begun"
                while [ ! -e "$1/canceled" ]; do sleep 0.05; done
                echo message && touch "$1/finished"
                """
        );
        List<String> command = List.of("/bin/sh", script.toString(), temporary.toString());
        Thread caller = Thread.ofPlatform().daemon().start(() -> assertThrows(
                InterruptedException.class,
                () -> Relaunch.onLinux(app.pid(), launcher, command, () -> false)
        ));
        awaitFile("begun");
        caller.interrupt();
        caller.join();
        Files.createFile(temporary.resolve("canceled"));
        awaitFile("finished");
        app.destroyForcibly().waitFor();
        Thread.sleep(500);
        assertNull(Programs.arguments(launcher));
    }

    private void awaitFile(String name) throws InterruptedException {
        // The time limit of the class ends this.
        while (Files.notExists(temporary.resolve(name))) {
            Thread.sleep(20);
        }
    }

    @Test
    void launcherGetsCleanEnvironment() {
        Path program = Path.of("/opt/spawnhelm/bin/Spawnhelm");
        Map<String, String> variables = new HashMap<>(Map.of(
                "_JPACKAGE_LAUNCHER",
                "123",
                "LD_LIBRARY_PATH",
                ":/opt/spawnhelm/lib/app",
                "HOME",
                "/home/alex"
        ));
        Relaunch.cleanEnvironment(variables, program);
        assertEquals(Map.of("HOME", "/home/alex"), variables);
        variables.put("LD_LIBRARY_PATH", "/usr/local/lib:/opt/spawnhelm/lib/app");
        Relaunch.cleanEnvironment(variables, program);
        assertEquals("/usr/local/lib", variables.get("LD_LIBRARY_PATH"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "--update-failed", "--update-failed 1.0", "--other 1.0.0", "--update-failed 1.0.0 x"})
    void ignoresOtherArguments(String arguments) {
        assertEquals(Optional.empty(), Relaunch.failedVersion(List.of(arguments.split(" "))));
    }

    @Test
    void readsFailedVersion() {
        assertEquals(Optional.of("1.0.0"), Relaunch.failedVersion(List.of("--update-failed", "1.0.0")));
        assertTrue(Relaunch.failedVersion(List.of()).isEmpty());
    }
}
