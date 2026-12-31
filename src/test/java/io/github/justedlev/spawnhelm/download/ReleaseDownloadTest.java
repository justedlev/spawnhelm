package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class ReleaseDownloadTest {

    private static final byte[] CONTENT = "content".getBytes(StandardCharsets.UTF_8);
    /**
     * The checksum of the content.
     */
    private static final String SHA256 = "ed7002b439e9ac845f22357d822bac1444730fbdb6016d3ec9432297b9ec9f73";
    private static final Release.File FILE = new Release.File("a.exe", CONTENT.length, SHA256);

    @TempDir
    Path folder;

    private FakeService service;
    private ReleaseDownload download;
    private Path target;

    @BeforeEach
    void setUp() throws IOException {
        service = new FakeService();
        service.serve("/v1.0.0/a.exe", CONTENT);
        download = new ReleaseDownload(new Downloader(Duration.ofSeconds(10)), service.uri());
        target = folder.resolve("a.exe");
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private void save(Release.File file) throws Exception {
        download.save(
                "1.0.0",
                file,
                target,
                share -> {
                }
        );
    }

    @Test
    void savesExpectedFile() throws Exception {
        double[] last = new double[1];
        download.save("1.0.0", FILE, target, share -> last[0] = share);
        assertEquals("content", Files.readString(target));
        assertEquals(1, last[0]);
    }

    @Test
    void deletesFileWithWrongContent() {
        service.serve("/v1.0.0/a.exe", "CONTENT".getBytes(StandardCharsets.UTF_8));
        assertChecksumError(FILE);
    }

    @Test
    void stopsWhenFileIsTooLong() {
        service.serve("/v1.0.0/a.exe", "content and more".getBytes(StandardCharsets.UTF_8));
        assertChecksumError(FILE);
    }

    @Test
    void deletesIncompleteFile() {
        service.serve("/v1.0.0/a.exe", "cont".getBytes(StandardCharsets.UTF_8));
        assertChecksumError(FILE);
    }

    private void assertChecksumError(Release.File file) {
        assertEquals("error.download.checksum", assertThrows(UserException.class, () -> save(file)).key());
        assertFalse(Files.exists(target));
    }

    @Test
    void deletesFileAfterCanceling() {
        assertThrows(
                InterruptedIOException.class,
                () -> download.save(
                        "1.0.0",
                        FILE,
                        target,
                        share -> {
                            throw new InterruptedIOException();
                        }
                )
        );
        assertFalse(Files.exists(target));
    }

    @Test
    void failsIfFileIsMissing() {
        assertThrows(
                Downloader.StatusException.class,
                () -> save(new Release.File("b.exe", CONTENT.length, SHA256))
        );
        assertFalse(Files.exists(target));
    }

    @Test
    void neverReplacesFile() throws IOException {
        Files.writeString(target, "mine");
        assertThrows(FileAlreadyExistsException.class, () -> save(FILE));
        assertEquals("mine", Files.readString(target));
    }

    /**
     * Neither the version nor the name can lead to another address.
     */
    @Test
    void onlyAsksForFilesOfRelease() {
        assertThrows(
                IllegalArgumentException.class,
                () -> download.save(
                        "1.0.0/../..",
                        FILE,
                        target,
                        share -> {
                        }
                )
        );
        assertThrows(
                Downloader.StatusException.class,
                () -> save(new Release.File("../v1.0.0/a.exe?x#y", CONTENT.length, SHA256))
        );
        assertTrue(service.requests().stream().allMatch("/v1.0.0/..%2Fv1.0.0%2Fa.exe%3Fx%23y"::equals));
        assertTrue(ReleaseDownload.ADDRESS.toString().startsWith("https://github.com/justedlev/spawnhelm/"));
    }
}
