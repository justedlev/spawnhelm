package io.github.justedlev.spawnkeeper.files;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HostSystemTest {

    @TempDir
    Path home;

    @ParameterizedTest
    @CsvSource({"Windows 11, true", "Windows Server 2025, true", "Linux, false", "Mac OS X, false"})
    void recognizesWindows(String name, boolean windows) {
        assertEquals(windows, with("os.name", name, HostSystem::isWindows));
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "java.exe"})
    void findsJavaOfThisApplication(String executable) throws Exception {
        Path java = Files.createFile(Files.createDirectory(home.resolve("bin")).resolve(executable));
        assertEquals(java.toString(), with("java.home", home.toString(), HostSystem::defaultJava));
    }

    /**
     * The runtime of an installed version can be without the program.
     */
    @Test
    void usesJavaOnPathIfRuntimeHasNone() throws Exception {
        assertEquals("java", with("java.home", home.toString(), HostSystem::defaultJava));
        Files.createDirectories(home.resolve("bin/java"));
        assertEquals("java", with("java.home", home.toString(), HostSystem::defaultJava));
    }

    private static <T> T with(String property, String value, Supplier<T> work) {
        String previous = System.setProperty(property, value);
        try {
            return work.get();
        } finally {
            System.setProperty(property, previous);
        }
    }
}
