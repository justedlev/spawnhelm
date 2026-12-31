package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PurpurCatalogTest {

    private static final byte[] JAR = "purpur content".getBytes(StandardCharsets.UTF_8);
    private static final String VERSIONS = "/v2/purpur";

    @TempDir
    Path directory;

    private FakeService service;
    private PurpurCatalog catalog;

    @BeforeEach
    void setUp() throws Exception {
        service = new FakeService();
        catalog = new PurpurCatalog(
                service.uri(),
                new VersionCatalog(service.uri().resolve("manifest"), Duration.ofSeconds(30)),
                Duration.ofSeconds(30)
        );
        service.serve("/manifest", "{'versions':[{'id':'2.0','type':'release','url':'B/minecraft'}]}");
        service.serve("/minecraft", "{'javaVersion':{'majorVersion':21}}");
        service.serve(VERSIONS, "{'metadata':{'current':'2.0'},'versions':['1.9','1.10','2.0','3.0']}");
        String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(JAR));
        service.serve(
                VERSIONS + "/2.0",
                "{'builds':{'all':[{'build':'4','result':'SUCCESS','metadata':{'type':'experimental'}},"
                        + "{'build':'5','result':'SUCCESS','metadata':{}},{'build':'6','result':'FAILURE'},"
                        + "{'build':'7','result':'SUCCESS'},{'build':'8','result':'FAILURE','md5':'00'}]}}"
        );
        service.serve(
                VERSIONS + "/3.0",
                "{'builds':{'all':[{'build':'7','result':'SUCCESS','metadata':{'type':'experimental'}}]}}"
        );
        service.serve(VERSIONS + "/2.0/7", build("SUCCESS", md5));
        service.serve(VERSIONS + "/2.0/7/download", JAR);
        service.serve(VERSIONS + "/3.0/7", build("SUCCESS", md5));
        service.serve(VERSIONS + "/3.0/7/download", JAR);
    }

    private static String build(String result, String md5) {
        return "{'build':'7','result':'" + result + "','md5':'" + md5 + "'}";
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private Version version(String id) throws Exception {
        return catalog.versions().stream().filter(version -> version.id().equals(id)).findFirst().orElseThrow();
    }

    private void assertNoFiles() throws IOException {
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void listsNewestVersionFirst() throws Exception {
        List<Version> versions = catalog.versions();
        assertEquals(List.of("3.0", "2.0", "1.10", "1.9"), versions.stream().map(Version::id).toList());
        // Purpur does not recommend versions after the current one yet.
        assertEquals(List.of(false, true, true, true), versions.stream().map(Version::stable).toList());
    }

    /**
     * Without this information, no version is presented as recommended.
     */
    @Test
    void marksAllVersionsWithoutCurrentOne() throws Exception {
        service.serve(VERSIONS, "{'metadata':{},'versions':['1.9','2.0']}");
        assertTrue(catalog.versions().stream().noneMatch(Version::stable));
    }

    @Test
    void reportsUnknownAnswer() {
        service.serve(VERSIONS, "{'error':'project not found'}");
        assertThrows(IOException.class, catalog::versions);
    }

    /**
     * The service does not tell the size, so the progress uses the size from the download itself.
     */
    @Test
    void downloadsNewestBuild() throws Exception {
        List<Double> progress = new ArrayList<>();
        var download = TestBuilds.download(catalog, version("2.0"), directory, progress::add);
        assertEquals(directory.resolve("server.jar"), download.jar());
        assertArrayEquals(JAR, Files.readAllBytes(download.jar()));
        assertEquals(21, download.javaVersion());
        assertEquals(1.0, progress.getLast());
    }

    @Test
    void acceptsUnknownJavaVersion() throws Exception {
        assertEquals(
                0,
                TestBuilds.download(
                        catalog,
                        version("3.0"),
                        directory,
                        value -> {
                        }
                ).javaVersion()
        );
    }

    @Test
    void rejectsDamagedDownload() throws Exception {
        service.serve(VERSIONS + "/2.0/7", build("SUCCESS", "00"));
        Version version = version("2.0");
        assertEquals(
                "error.download.checksum",
                assertThrows(
                        UserException.class,
                        () -> TestBuilds.download(
                                catalog,
                                version,
                                directory,
                                value -> {
                                }
                        )
                ).key()
        );
        assertNoFiles();
    }

    @Test
    void rejectsBuildWithoutChecksum() throws Exception {
        service.serve(VERSIONS + "/2.0/7", "{'build':'7','result':'SUCCESS','md5':null}");
        Version version = version("2.0");
        assertTrue(assertThrows(
                IOException.class,
                () -> TestBuilds.download(
                        catalog,
                        version,
                        directory,
                        value -> {
                        }
                )
        )
                .getMessage().contains("no checksum"));
        assertNoFiles();
    }

    /**
     * The service answers with 404 if no build of a version was successful.
     */
    @Test
    void reportsVersionWithoutSuccessfulBuild() throws Exception {
        Version missing = version("1.9");
        assertEquals(
                "error.download.no-build",
                assertThrows(
                        UserException.class,
                        () -> TestBuilds.download(
                                catalog,
                                missing,
                                directory,
                                value -> {
                                }
                        )
                ).key()
        );
        service.serve(VERSIONS + "/1.10", "{'builds':{'latest':null,'all':[{'build':'7','result':'FAILURE'}]}}");
        Version failed = version("1.10");
        assertEquals(
                "error.download.no-build",
                assertThrows(
                        UserException.class,
                        () -> TestBuilds.download(
                                catalog,
                                failed,
                                directory,
                                value -> {
                                }
                        )
                ).key()
        );
        assertNoFiles();
    }

    @Test
    void offersSuccessfulBuilds() throws Exception {
        Version version = version("2.0");
        assertNull(service.received(VERSIONS + "/2.0"));
        List<Build> builds = catalog.builds(version);
        assertEquals(List.of("7", "5", "4"), TestBuilds.ids(builds));
        assertEquals(List.of("7", "5"), TestBuilds.stable(builds));
        assertEquals("7", TestBuilds.recommended(builds).id());
        assertNull(service.received(VERSIONS + "/3.0"));
        List<Build> experimental = catalog.builds(version("3.0"));
        assertEquals(List.of(), TestBuilds.stable(experimental));
        assertEquals("7", TestBuilds.recommended(experimental).id());
    }

    @Test
    void downloadsChosenBuildOrNothing() throws Exception {
        Version version = version("2.0");
        Build build = TestBuilds.find(catalog, version, "5");
        assertGone(version, build);
        service.serve(VERSIONS + "/2.0/5", build("FAILURE", ""));
        assertGone(version, build);
        String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(JAR));
        service.serve(VERSIONS + "/2.0/5", build("SUCCESS", md5));
        assertGone(version, build);
        service.serve(VERSIONS + "/2.0/5/download", JAR);
        catalog.download(
                version,
                build,
                directory,
                value -> {
                }
        );
        assertNull(service.received(VERSIONS + "/2.0/7"));
    }

    private void assertGone(Version version, Build build) throws IOException {
        UserException failure = assertThrows(
                UserException.class,
                () -> catalog.download(
                        version,
                        build,
                        directory,
                        value -> {
                        }
                )
        );
        assertEquals("error.download.build-gone", failure.key());
        assertEquals(List.of("5", "2.0"), List.of(failure.arguments()));
        assertNoFiles();
    }
}
