package io.github.justedlev.spawnhelm.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Tells what this application runs on: the operating system and the Java.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LocalSystem {

    public static boolean isWindows() {
        return System.getProperty("os.name").startsWith("Windows");
    }

    /**
     * The Java running this application, or the one on the PATH when the runtime has no launcher.
     */
    public static String defaultJava() {
        return Stream.of("java", "java.exe")
                .map(executable -> Path.of(System.getProperty("java.home"), "bin", executable))
                .filter(Files::isRegularFile)
                .findFirst()
                .map(Path::toString)
                .orElse("java");
    }
}
