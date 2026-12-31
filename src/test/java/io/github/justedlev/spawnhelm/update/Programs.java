package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.files.LocalSystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Small scripts that stand in for the launcher of Spawnhelm, the installer, and the package managers.
 */
final class Programs {

    private Programs() {
    }

    /**
     * Creates a program that writes its arguments to a file next to it, whose name ends with {@code .out}.
     *
     * @param name with the ending {@code .cmd} on Windows
     */
    static Path create(Path folder, String name, int exitCode) throws IOException {
        Files.createDirectories(folder);
        Path program = folder.resolve(name);
        if (LocalSystem.isWindows()) {
            Files.writeString(
                    program,
                    "@echo off\r\n(echo run %*)> \"%~dp0" + name + ".tmp\"\r\nmove /y \"%~dp0" + name + ".tmp\" \"%~dp0"
                            + name + ".out\" >nul\r\nexit /b " + exitCode + "\r\n"
            );
        } else {
            script(program, """
                    echo message of %s
                    echo "run $*" > "$0.tmp"
                    mv "$0.tmp" "$0.out"
                    exit %d
                    """.formatted(name, exitCode));
        }
        return program;
    }

    /**
     * Only for Linux.
     */
    static Path script(Path program, String content) throws IOException {
        Files.createDirectories(program.getParent());
        Files.writeString(program, "#!/bin/sh\n" + content);
        assertTrue(program.toFile().setExecutable(true));
        return program;
    }

    /**
     * Returns the arguments that a program got, or null if it did not run.
     */
    static String arguments(Path program) throws IOException {
        Path output = program.resolveSibling(program.getFileName() + ".out");
        return Files.exists(output) ? Files.readString(output).strip().replaceFirst("^run ?", "") : null;
    }

    static String awaitArguments(Path program) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (arguments(program) == null) {
            assertTrue(System.nanoTime() < end, () -> "Did not run: " + program);
            Thread.sleep(20);
        }
        return arguments(program);
    }

    /**
     * Starts a process that runs until it is stopped, instead of Spawnhelm itself.
     */
    static Process startApplication() throws IOException {
        return new ProcessBuilder(
                LocalSystem.defaultJava(),
                "-cp",
                System.getProperty("java.class.path"),
                Waiting.class.getName()
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    static final class Waiting {

        private Waiting() {
        }

        public static void main(String[] args) throws InterruptedException {
            Thread.sleep(120_000);
        }
    }
}
