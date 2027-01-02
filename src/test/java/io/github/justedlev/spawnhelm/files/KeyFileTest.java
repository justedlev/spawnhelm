package io.github.justedlev.spawnhelm.files;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class KeyFileTest {

    @TempDir
    Path directory;

    private Path path;
    private KeyFile file;

    @BeforeEach
    void setUp() {
        path = directory.resolve("data/service.key");
        file = new KeyFile(path);
    }

    @Test
    void savesReplacesAndDeletesKey() throws IOException {
        assertEquals(Optional.empty(), file.load());
        file.delete();
        file.save("$2a$10$first");
        file.save("second");
        assertEquals(Optional.of("second"), file.load());
        file.delete();
        assertFalse(Files.exists(path));
    }

    @Test
    void onlyOwnerCanReadKey() throws IOException {
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Files.createDirectories(path.getParent());
        // A file that someone has created by hand does not keep its permissions.
        Files.writeString(path, "old");
        file.save("new");
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "two words", "line\nbreak", "\u043a\u043b\u044e\u0447"})
    void refusesTextThatIsNoKey(String text) throws IOException {
        assertThrows(IllegalArgumentException.class, () -> file.save(text));
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
        assertEquals(Optional.empty(), file.load());
    }

    @Test
    void acceptsLineBreakAtEnd() throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "key\r\n");
        assertEquals(Optional.of("key"), file.load());
    }
}
