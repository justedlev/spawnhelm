package io.github.justedlev.spawnkeeper.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * The operating system and the Java that this application runs on.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HostSystem {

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
