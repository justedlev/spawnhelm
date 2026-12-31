package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ReleaseCheck;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The separate process that waits until Spawnhelm has ended, and then starts it again. A program cannot do this for
 * itself, and on Windows it cannot replace its own files either.
 *
 * <p>The scripts never change. Everything else gets into them as an argument or a variable, so that no path can become
 * a part of a command.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class Relaunch {

    /**
     * The argument that tells Spawnhelm that the installer has failed. The version follows.
     */
    private static final String FAILED = "--update-failed";

    /**
     * Arguments: the process ID and the launcher of Spawnhelm, and then the command that installs the package, if any.
     * This command runs first, while Spawnhelm is open. Its exit code is the exit code of the script if it fails.
     *
     * <p>The command writes to a file without a name. If the user cancels, nobody reads the output of this script
     * anymore, and a package manager that writes to it could end in the middle of the installation.
     */
    private static final String SHELL = """
            app=$1
            launcher=$2
            shift 2
            if [ "$#" -gt 0 ]; then
                log=$(mktemp) && exec 3>"$log" 4<"$log" && rm -f "$log" || exit 1
                "$@" </dev/null >&3 2>&1 3>&- 4<&-
                code=$?
                if [ "$code" -ne 0 ]; then
                    cat <&4
                    exit "$code"
                fi
                exec 3>&- 4<&-
            fi
            echo "spawnhelm-update: ready"
            while kill -0 "$app" 2>/dev/null; do
                sleep 0.2
            done
            exec "$launcher" </dev/null >/dev/null 2>&1
            """;

    /**
     * Without quotation marks, which Java and PowerShell would interpret differently. The installer does not run while
     * a program from the folder of Spawnhelm is open, because Windows could close it: a second window of Spawnhelm, or
     * a server that uses its Java.
     */
    private static final String POWERSHELL = """
            $ProgressPreference = 'SilentlyContinue';
            $launcher = $env:SPAWNHELM_LAUNCHER;
            $folder = $env:SPAWNHELM_FOLDER;
            $installer = $env:SPAWNHELM_INSTALLER;
            $download = $env:SPAWNHELM_DOWNLOAD;
            $version = $env:SPAWNHELM_VERSION;
            Write-Output 'spawnhelm-update: ready';
            Wait-Process -Id $env:SPAWNHELM_PROCESS -ErrorAction SilentlyContinue;
            Remove-Item Env:SPAWNHELM_*;
            $failed = $false;
            if ($installer) {
                for ($i = 0; $i -lt 100; $i++) {
                    $open = Get-Process | Where-Object {
                        $_.Path -and $_.Path.StartsWith($folder, 'OrdinalIgnoreCase')
                    };
                    if (-not $open) { break };
                    Start-Sleep -Milliseconds 200;
                };
                $failed = $true;
                if (-not $open) {
                    try {
                        $setup = Start-Process -FilePath $installer -ArgumentList '/passive', '/norestart'
                            -Wait -PassThru -ErrorAction Stop;
                        $failed = $setup.ExitCode -notin 0, 1641, 3010;
                    } catch { };
                };
                Remove-Item -LiteralPath $download -Recurse -Force -ErrorAction SilentlyContinue;
            };
            if ($failed) {
                Start-Process -FilePath $launcher -ArgumentList '--update-failed', $version;
            } else {
                Start-Process -FilePath $launcher;
            }
            """;

    private static final String READY = "spawnhelm-update: ready";
    private static final Duration START_LIMIT = Duration.ofSeconds(60);
    private static final Duration CANCEL_INTERVAL = Duration.ofMillis(100);
    private static final int SHOWN_LINES = 6;

    /**
     * The package was not installed.
     */
    static final class InstallException extends Exception {

        final int exitCode;
        final String output;

        private InstallException(int exitCode, String output) {
            super("Exit code " + exitCode);
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private final Process process;

    /**
     * Finds the version that was not installed before this start, in the arguments of the application.
     */
    public static Optional<String> failedVersion(List<String> arguments) {
        return Optional.of(arguments)
                .filter(all -> all.size() == 2 && all.getFirst().equals(FAILED))
                .map(List::getLast)
                .filter(ReleaseCheck::isRelease);
    }

    /**
     * Installs a package on Linux, and then waits for the end of a process. This has no time limit, because the user
     * may have to enter a password.
     *
     * @param app      the process to wait for
     * @param command  installs the package. Empty if there is none.
     * @param canceled whether the user does not want the installation anymore. A package manager that has already begun
     *                 finishes its work, and this method returns normally then.
     */
    static Relaunch onLinux(long app, Path launcher, List<String> command, BooleanSupplier canceled)
            throws IOException, InterruptedException, UserException, InstallException {
        List<String> arguments = new ArrayList<>(List.of(
                "/bin/sh",
                "-c",
                SHELL,
                "spawnhelm-update",
                Long.toString(app),
                launcher.toString()
        ));
        arguments.addAll(command);
        return start(new ProcessBuilder(arguments), launcher, command.isEmpty() ? START_LIMIT : null, canceled);
    }

    /**
     * Waits for the end of a process on Windows, and installs a new version then.
     *
     * @param app       the process to wait for
     * @param folder    the installer waits until no program from here is running
     * @param installer null if there is none. Its folder is deleted afterwards.
     */
    static Relaunch onWindows(long app, Path launcher, Path folder, Path installer, String version)
            throws IOException, InterruptedException, UserException, InstallException {
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
                        .toString(),
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                POWERSHELL.replaceAll("\\s+", " ").strip()
        );
        Map<String, String> variables = builder.environment();
        variables.put("SPAWNHELM_PROCESS", Long.toString(app));
        variables.put("SPAWNHELM_LAUNCHER", launcher.toString());
        // With the separator, because another folder can begin with the same name.
        variables.put("SPAWNHELM_FOLDER", folder + File.separator);
        variables.put("SPAWNHELM_VERSION", version);
        if (installer != null) {
            variables.put("SPAWNHELM_INSTALLER", installer.toString());
            variables.put("SPAWNHELM_DOWNLOAD", installer.getParent().toString());
        }
        return start(builder, launcher, START_LIMIT, () -> false);
    }

    /**
     * @param limit how long the process may take until it waits, or null
     */
    private static Relaunch start(ProcessBuilder builder, Path launcher, Duration limit, BooleanSupplier canceled)
            throws IOException, InterruptedException, UserException, InstallException {
        cleanEnvironment(builder.environment(), launcher);
        // Not the folder of the application, which Windows could not replace then.
        builder.directory(new File(System.getProperty("user.home")));
        // Read together, so that neither of them can fill up and block the process.
        Process process = builder.redirectErrorStream(true).start();
        boolean waiting = false;
        try {
            process.getOutputStream().close();
            List<String> output = new ArrayList<>();
            Thread reader = Thread.ofPlatform().daemon().name("update-output").start(() -> read(process, output));
            if (limit == null) {
                while (!reader.join(CANCEL_INTERVAL)) {
                    // Again each time, because the program that asks may not have started before.
                    if (canceled.getAsBoolean()) {
                        endQuestion(process);
                    }
                }
            } else {
                reader.join(limit);
            }
            synchronized (output) {
                waiting = !output.isEmpty() && output.getLast().equals(READY) && process.isAlive();
                if (!waiting) {
                    if (reader.isAlive()) {
                        throw new UserException("error.update.process");
                    }
                    throw new InstallException(process.waitFor(), lastLines(output));
                }
            }
            return new Relaunch(process);
        } finally {
            if (!waiting) {
                endQuestion(process);
                process.destroy();
            }
        }
    }

    /**
     * Closes the question for the password. A package manager that already has administrator rights must finish its
     * work. This user cannot end it, except for the administrator, who is never asked.
     */
    private static void endQuestion(Process process) {
        if (!System.getProperty("user.name").equals("root")) {
            process.descendants().forEach(ProcessHandle::destroy);
        }
    }

    /**
     * Ends when the process waits, or when it has ended.
     */
    private static void read(Process process, List<String> output) {
        // Not closed, because the process may still write something while it waits.
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(process.getInputStream(), Charset.defaultCharset()));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (output) {
                    output.add(line.strip());
                }
                if (line.strip().equals(READY)) {
                    return;
                }
            }
        } catch (IOException e) {
            // The process was stopped.
        }
    }

    private static String lastLines(List<String> output) {
        List<String> lines = output.stream().filter(line -> !line.isBlank()).toList();
        return lines.isEmpty() ? "-" : lines.stream()
                .skip(Math.max(0, lines.size() - SHOWN_LINES))
                .collect(Collectors.joining("\n"));
    }

    /**
     * The launcher on Linux recognizes from these variables that it has already prepared the start of Java, and would
     * skip that in the new process.
     */
    static void cleanEnvironment(Map<String, String> variables, Path launcher) {
        variables.remove("_JPACKAGE_LAUNCHER");
        String libraries = variables.remove("LD_LIBRARY_PATH");
        if (libraries != null) {
            String others = Stream.of(libraries.split(":"))
                    .filter(folder -> !folder.isBlank())
                    .filter(folder -> !Path.of(folder).startsWith(launcher.getParent().getParent()))
                    .collect(Collectors.joining(":"));
            if (!others.isEmpty()) {
                variables.put("LD_LIBRARY_PATH", others);
            }
        }
    }

    /**
     * Spawnhelm does not start again by itself then.
     */
    void cancel() {
        process.destroy();
    }
}
