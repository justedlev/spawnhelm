package io.github.justedlev.spawnhelm.mods.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The expected numbers come from another implementation of MurmurHash2.
 */
class FingerprintTest {

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource({"'', 1540447798", "a, 626045324", "abcd, 3376380438", "content of a file, 506127984"})
    void calculatesNumberOfText(String content, long expected) throws IOException {
        assertEquals(expected, fingerprint(content.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void ignoresWhitespace() throws IOException {
        assertEquals(3376380438L, fingerprint("a b\tc\r\nd".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void readsEveryByte() throws IOException {
        byte[] content = new byte[256];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) i;
        }
        assertEquals(2094645347L, fingerprint(content));
    }

    private long fingerprint(byte[] content) throws IOException {
        return Fingerprint.of(Files.write(directory.resolve("a.jar"), content));
    }
}
