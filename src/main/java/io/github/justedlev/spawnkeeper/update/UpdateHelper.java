package io.github.justedlev.spawnkeeper.update;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A script that continues after Spawnkeeper has closed: it installs the new version, if necessary, and starts
 * Spawnkeeper again. A program cannot replace its own files on Windows.
 *
 * <p>All values are passed as environment variables or arguments, so nothing in the script has to be quoted.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class UpdateHelper {

    /**
     * Tells the application that starts afterwards which version it should be.
     */
    static final String VERSION = "SPAWNKEEPER_UPDATE";
    /**
     * The exit code of the installer, for the log.
     */
    static final String CODE = "SPAWNKEEPER_UPDATE_CODE";
    private static final String PROCESS = "SPAWNKEEPER_UPDATE_PROCESS";
    private static final String LAUNCHER = "SPAWNKEEPER_UPDATE_LAUNCHER";
    private static final String FILE = "SPAWNKEEPER_UPDATE_FILE";

    /**
     * The arguments are the command that installs the new version, or none. Changes nothing if Spawnkeeper does not
     * close within a minute.
     */
    private static final String LINUX = """
            count=0
            while kill -0 "$SPAWNKEEPER_UPDATE_PROCESS" 2>/dev/null; do
                count=$((count + 1))
                [ "$count" -le 300 ] || exit 1
                sleep 0.2
            done
            if [ "$#" -gt 0 ]; then
                "$@"
                export SPAWNKEEPER_UPDATE_CODE="$?"
                rm -f -- "$SPAWNKEEPER_UPDATE_FILE"
                rmdir -- "$(dirname -- "$SPAWNKEEPER_UPDATE_FILE")"
            fi
            launcher="$SPAWNKEEPER_UPDATE_LAUNCHER"
            unset SPAWNKEEPER_UPDATE_PROCESS SPAWNKEEPER_UPDATE_FILE SPAWNKEEPER_UPDATE_LAUNCHER
            exec "$launcher"
            """;

    /**
     * Must not contain double quotes, because it is a single argument. The launcher is a process of its own that ends
     * shortly after the application.
     */
    private static final String WINDOWS = """
            $id = [int]$env:SPAWNKEEPER_UPDATE_PROCESS
            $launcher = $env:SPAWNKEEPER_UPDATE_LAUNCHER
            $file = $env:SPAWNKEEPER_UPDATE_FILE
            $end = (Get-Date).AddMinutes(1)
            while (Get-Process | Where-Object { $_.Id -eq $id -or $_.Path -eq $launcher }) {
                if ((Get-Date) -gt $end) { exit 1 }
                Start-Sleep -Milliseconds 200
            }
            if ($file) {
                try {
                    $setup = Start-Process -FilePath $file -ArgumentList '/passive', '/norestart' -PassThru -Wait
                    $env:SPAWNKEEPER_UPDATE_CODE = $setup.ExitCode
                } catch {
                    $env:SPAWNKEEPER_UPDATE_CODE = -1
                }
                Remove-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue
                Remove-Item -LiteralPath (Split-Path -LiteralPath $file) -Force -ErrorAction SilentlyContinue
            }
            Remove-Item Env:SPAWNKEEPER_UPDATE_PROCESS, Env:SPAWNKEEPER_UPDATE_LAUNCHER
            Remove-Item Env:SPAWNKEEPER_UPDATE_FILE -ErrorAction SilentlyContinue
            Start-Process -FilePath $launcher
            """;

    /**
     * @param file    the downloaded installer, which is deleted together with its folder, or null if nothing has to be
     *                installed
     * @param install the command for the installation on Linux, which is empty in the same case
     */
    static ProcessBuilder create(
            boolean windows, long process, Path launcher, String version, Path file, List<String> install
    ) {
        ProcessBuilder builder = new ProcessBuilder(windows ? windowsCommand() : linuxCommand(install))
                .redirectInput(ProcessBuilder.Redirect.from(new File(windows ? "NUL" : "/dev/null")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        Map<String, String> environment = builder.environment();
        // Left there if this copy was itself started after an update.
        environment.remove(CODE);
        environment.remove(FILE);
        environment.put(VERSION, version);
        environment.put(PROCESS, Long.toString(process));
        environment.put(LAUNCHER, launcher.toString());
        if (file != null) {
            environment.put(FILE, file.toString());
        }
        return builder;
    }

    private static List<String> linuxCommand(List<String> install) {
        List<String> command = new ArrayList<>(List.of("/bin/sh", "-c", LINUX, "spawnkeeper-update"));
        command.addAll(install);
        return command;
    }

    private static List<String> windowsCommand() {
        // Not a program with this name in the current folder or somewhere else on the PATH.
        String system = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
        return List.of(
                system + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
                "-NoProfile", "-NonInteractive", "-Command", WINDOWS
        );
    }
}
