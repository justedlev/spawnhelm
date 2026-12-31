package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FabricCatalogTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String CONTENT = "launcher content";

    @TempDir
    Path directory;

    private FakeService service;
    private FabricCatalog catalog;

    @BeforeEach
    void setUp() throws Exception {
        service = new FakeService();
        VersionCatalog minecraft = new VersionCatalog(service.uri().resolve("manifest"), TIMEOUT);
        catalog = new FabricCatalog(service.uri(), minecraft, TIMEOUT);
        for (String version : List.of("2.0", "3.0%20Pre%201")) {
            service.serve(
                    "/v2/versions/loader/" + version,
                    "[{'loader':{'version':'0.20.0','stable':false}},{'loader':{'version':'0.19.4','stable':true}},"
                            + "{'loader':{'version':'0.12.0','stable':false}},"
                            + "{'loader':{'version':'0.11.7','stable':false}},"
                            + "{'loader':{'version':'0.10.6+build.214','stable':false}}]"
            );
        }
        service.serve("/v2/versions/installer", "[{'version':'2.0','stable':true}]");
        service.serve(
                "/v2/versions/game",
                "[{'version':'3.0 Pre 1','stable':false},{'version':'2.0','stable':true},"
                        + "{'version':'special','stable':false}]"
        );
        service.serve("/manifest", "{'versions':[{'id':'2.0','type':'release','url':'B/minecraft'}]}");
        service.serve("/minecraft", "{'javaVersion':{'majorVersion':21}}");
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    /**
     * Creates a launcher without compression, so a test can damage its content.
     */
    private static byte[] launcher(String gameVersion) throws IOException {
        return launcher(gameVersion, "0.19.4");
    }

    private static byte[] launcher(String gameVersion, String loader) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(content)) {
            for (String[] file : new String[][]{{"Launcher.class", CONTENT},
                    {"install.properties", "fabric-loader-version=" + loader + "\ngame-version=" + gameVersion}}) {
                byte[] data = file[1].getBytes(StandardCharsets.UTF_8);
                CRC32 checksum = new CRC32();
                checksum.update(data);
                ZipEntry entry = new ZipEntry(file[0]);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(data.length);
                entry.setCrc(checksum.getValue());
                zip.putNextEntry(entry);
                zip.write(data);
            }
        }
        return content.toByteArray();
    }

    private void serveLauncher(String version, byte[] content) {
        service.serve("/v2/versions/loader/" + version + "/0.19.4/2.0/server/jar", content);
    }

    private void assertRejected(byte[] content) throws Exception {
        serveLauncher("2.0", content);
        Version version = catalog.versions().get(1);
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
    void downloadsLauncherWithNewestStableLoader() throws Exception {
        byte[] launcher = launcher("2.0");
        serveLauncher("2.0", launcher);
        List<Version> versions = catalog.versions();
        assertEquals(List.of(false, true, false), versions.stream().map(Version::stable).toList());
        var download = TestBuilds.download(
                catalog,
                versions.get(1),
                directory,
                value -> {
                }
        );
        assertEquals(directory.resolve("server.jar"), download.jar());
        assertArrayEquals(launcher, Files.readAllBytes(download.jar()));
        assertEquals(21, download.javaVersion());
    }

    @Test
    void downloadsVersionsThatMojangDoesNotList() throws Exception {
        serveLauncher("3.0%20Pre%201", launcher("3.0 Pre 1"));
        assertEquals(
                0,
                TestBuilds.download(
                        catalog,
                        catalog.versions().get(0),
                        directory,
                        value -> {
                        }
                ).javaVersion()
        );
    }

    @Test
    void rejectsDamagedLauncher() throws Exception {
        byte[] launcher = launcher("2.0");
        byte[] changed = launcher.clone();
        changed[new String(launcher, StandardCharsets.ISO_8859_1).indexOf(CONTENT)]++;
        assertRejected(changed);
        assertRejected(Arrays.copyOf(launcher, launcher.length / 2));
        assertRejected("<html>".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsLauncherForOtherVersion() throws Exception {
        assertRejected(launcher("1.0"));
        assertRejected(launcher("2.0", "0.20.0"));
    }

    /**
     * The service only marks the newest stable loader, and creates no servers with loaders before 0.12.
     */
    @Test
    void offersLoadersForServers() throws Exception {
        Version version = catalog.versions().get(1);
        assertNull(service.received("/v2/versions/loader/2.0"));
        List<Build> builds = catalog.builds(version);
        assertEquals(List.of("0.20.0", "0.19.4", "0.12.0"), TestBuilds.ids(builds));
        assertEquals(List.of("0.19.4", "0.12.0"), TestBuilds.stable(builds));
        assertEquals("0.19.4", TestBuilds.recommended(builds).id());
        assertNull(service.received("/v2/versions/loader/3.0%20Pre%201"));
    }

    @Test
    void downloadsChosenLoader() throws Exception {
        byte[] launcher = launcher("2.0", "0.12.0");
        service.serve("/v2/versions/loader/2.0/0.12.0/2.0/server/jar", launcher);
        Version version = catalog.versions().get(1);
        Path jar = catalog.download(
                version,
                TestBuilds.find(catalog, version, "0.12.0"),
                directory,
                value -> {
                }
        ).jar();
        assertArrayEquals(launcher, Files.readAllBytes(jar));
        assertNull(service.received("/v2/versions/loader/2.0/0.19.4/2.0/server/jar"));
    }

    @Test
    void neverReplacesMissingLoader() throws Exception {
        serveLauncher("2.0", launcher("2.0"));
        service.fail("/v2/versions/loader/2.0/0.12.0/2.0/server/jar", 400);
        Version version = catalog.versions().get(1);
        Build build = TestBuilds.find(catalog, version, "0.12.0");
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
        assertEquals(List.of("0.12.0", "2.0"), List.of(failure.arguments()));
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }
}
