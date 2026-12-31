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
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperCatalogTest {

    private static final byte[] JAR = "paper content".getBytes(StandardCharsets.UTF_8);
    private static final String VERSIONS = "/v3/projects/paper/versions/";

    @TempDir
    Path directory;

    private FakeService service;
    private PaperCatalog catalog;

    @BeforeEach
    void setUp() throws Exception {
        service = new FakeService();
        catalog = new PaperCatalog(PaperCatalog.Project.PAPER, service.uri(), Duration.ofSeconds(30));
        service.serve(
                "/graphql",
                "{'data':{'project':{'versions':{'nodes':["
                        + "{'key':'3.0','stable':{'nodes':[]},'latest':{'nodes':[{'number':9}]}},"
                        + "{'key':'2.0','stable':{'nodes':[{'number':7}]},'latest':{'nodes':[{'number':8}]}},"
                        + "{'key':'1.0','stable':{'nodes':[]},'latest':{'nodes':[]}}]}}}}"
        );
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JAR));
        service.serve(VERSIONS + "2.0", "{'version':{'id':'2.0','java':{'version':{'minimum':21}}}}");
        // Not in order on purpose: the numbers decide.
        service.serve(
                VERSIONS + "2.0/builds",
                "[{'id':8,'channel':'BETA'},{'id':5,'channel':'RECOMMENDED'},{'id':7,'channel':'STABLE'},"
                        + "{'id':6,'channel':'ALPHA'},{'id':10,'channel':'ALPHA'}]"
        );
        service.serve(VERSIONS + "3.0/builds", "[{'id':9,'channel':'ALPHA'},{'id':1,'channel':'ALPHA'}]");
        service.serve(VERSIONS + "2.0/builds/7", build(sha256));
        service.serve(VERSIONS + "3.0", "{'version':{'id':'3.0','java':null}}");
        service.serve(VERSIONS + "3.0/builds/9", build("00"));
        service.serve("/paper.jar", JAR);
    }

    private static String build(String sha256) {
        return "{'downloads':{'server:default':{'url':'B/paper.jar','size':13,'checksums':{'sha256':'"
                + sha256 + "'}}}}";
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    @Test
    void marksVersionsWithoutStableBuild() throws Exception {
        List<Version> versions = catalog.versions();
        // A version without any build cannot be downloaded.
        assertEquals(List.of("3.0", "2.0"), versions.stream().map(Version::id).toList());
        assertFalse(versions.get(0).stable());
        assertTrue(versions.get(1).stable());
        assertTrue(service.received("/graphql").startsWith("{\"query\":"));
        assertTrue(service.received("/graphql").endsWith("\"variables\":{\"project\":\"paper\"}}"));
    }

    @Test
    void downloadsNewestStableBuild() throws Exception {
        double[] progress = new double[1];
        var download = TestBuilds.download(catalog, catalog.versions().get(1), directory, value -> progress[0] = value);
        assertEquals(directory.resolve("server.jar"), download.jar());
        assertArrayEquals(JAR, Files.readAllBytes(download.jar()));
        assertEquals(21, download.javaVersion());
        assertEquals(1.0, progress[0]);
    }

    @Test
    void downloadsFolia() throws Exception {
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JAR));
        service.serve("/v3/projects/folia/versions/2.0", "{'version':{'java':{'version':{'minimum':25}}}}");
        service.serve("/v3/projects/folia/versions/2.0/builds", "[{'id':7,'channel':'STABLE'}]");
        service.serve("/v3/projects/folia/versions/2.0/builds/7", build(sha256));
        catalog = new PaperCatalog(PaperCatalog.Project.FOLIA, service.uri(), Duration.ofSeconds(30));
        var download = TestBuilds.download(
                catalog,
                catalog.versions().get(1),
                directory,
                value -> {
                }
        );
        assertTrue(service.received("/graphql").endsWith("\"variables\":{\"project\":\"folia\"}}"));
        assertArrayEquals(JAR, Files.readAllBytes(download.jar()));
        assertEquals(25, download.javaVersion());
    }

    @Test
    void rejectsDamagedDownload() throws Exception {
        Version version = catalog.versions().get(0);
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
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void offersBuildsOfChosenVersionOnly() throws Exception {
        List<Version> versions = catalog.versions();
        assertNull(service.received(VERSIONS + "2.0/builds"));
        List<Build> builds = catalog.builds(versions.get(1));
        assertEquals(List.of("10", "8", "7", "6", "5"), TestBuilds.ids(builds));
        assertEquals(List.of("7", "5"), TestBuilds.stable(builds));
        assertEquals("7", TestBuilds.recommended(builds).id());
        assertNull(service.received(VERSIONS + "3.0/builds"));
        // The newest one, because none is stable.
        assertEquals("9", TestBuilds.recommended(catalog.builds(versions.get(0))).id());
    }

    @Test
    void downloadsChosenBuildOrNothing() throws Exception {
        Version version = catalog.versions().get(1);
        Build build = TestBuilds.find(catalog, version, "5");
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
        assertNull(service.received("/paper.jar"));
        service.serve(
                VERSIONS + "2.0/builds/5",
                build(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JAR)))
        );
        catalog.download(
                version,
                build,
                directory,
                value -> {
                }
        );
        assertNull(service.received(VERSIONS + "2.0/builds/7"));
    }

    @Test
    void explainsVersionWhoseBuildsAreGone() throws Exception {
        Version version = catalog.versions().get(1);
        service.serve(VERSIONS + "2.0/builds", "[]");
        assertEquals(
                "error.download.no-build",
                assertThrows(UserException.class, () -> catalog.builds(version)).key()
        );
    }

    @Test
    void reportsRejectedQuery() {
        service.serve("/graphql", "{'errors':[{'message':'too complex'}]}");
        assertTrue(assertThrows(IOException.class, catalog::versions).getMessage().contains("too complex"));
    }
}
