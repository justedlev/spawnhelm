package io.github.justedlev.spawnhelm.files;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalSystemTest {

    /**
     * Otherwise servers and installers would start with another Java from the PATH, or with none.
     */
    @Test
    void findsTheJavaOfThisApplication() {
        Path java = Path.of(LocalSystem.defaultJava());
        assertEquals(Path.of(System.getProperty("java.home"), "bin"), java.getParent());
        assertTrue(Files.isExecutable(java));
    }
}
