package io.github.justedlev.spawnkeeper.update;

import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.download.FakeService;
import io.github.justedlev.spawnkeeper.download.Release;
import io.github.justedlev.spawnkeeper.download.ReleaseDownload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class AppUpdaterTest {

    private static final String OLD = "1.2.0";
    private static final String NEW = "1.3.0";
    private static final AppUpdater.Progress IGNORED = progress(() -> {
    });

    @TempDir
    Path temporary;

    private final List<ProcessBuilder> started = new ArrayList<>();
    private FakeService service;
    private Path root;

    @BeforeEach
    void setUp() throws Exception {
        service = new FakeService();
        root = temporary.resolve("My Spawnkeeper");
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private static AppUpdater.Progress progress(Runnable unpacking) {
        return new AppUpdater.Progress() {
            @Override
            public void accept(double share) {
            }

            @Override
            public void unpacking() {
                unpacking.run();
            }
        };
    }

    private AppUpdater updater(PackageType type, String version) throws IOException {
        return new AppUpdater(
                type, TestImage.create(root, version, type.isWindows()),
                new ReleaseDownload(Duration.ofSeconds(10)), started::add
        );
    }

    private Release release(PackageType type, String version, byte[] content) throws Exception {
        String name = type.fileName(version);
        service.serve("/" + name, content);
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        return new Release(
                version, "", List.of(new Release.File(name, service.uri().resolve(name), content.length, sha256)));
    }

    /**
     * What users can have in the folder of the portable version.
     */
    private Map<String, String> addUserFiles() throws IOException {
        Map<String, String> files = Map.of(
                "data/servers.json", "[]", "servers/First/world/level.dat", "world", "notes.txt", "mine",
                "app/update.txt", "mine", "java/bin/java", "mine"
        );
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = root.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        return files;
    }

    private String configuration() throws IOException {
        return Files.readString(root.resolve("app/Spawnkeeper.cfg"));
    }

    @Test
    void keepsOldVersionUntilInstallation() throws Exception {
        AppUpdater updater = updater(PackageType.ZIP, OLD);
        Map<String, String> user = addUserFiles();
        Map<String, String> before = TestImage.contents(root);
        PreparedUpdate update = updater.prepare(release(PackageType.ZIP, NEW, TestImage.zip(NEW)), IGNORED);
        // If the computer lost its power now, the launcher would still start the old version.
        Map<String, String> prepared = TestImage.contents(root);
        assertTrue(prepared.entrySet().containsAll(before.entrySet()));
        assertEquals("application " + NEW, prepared.get("app/1.3.0/app/spawnkeeper-1.3.0.jar"));
        assertEquals(List.of(), started);

        assertTrue(update.install());
        Map<String, String> after = TestImage.contents(root);
        before.remove("app/Spawnkeeper.cfg");
        assertTrue(after.entrySet().containsAll(before.entrySet()));
        assertTrue(after.entrySet().containsAll(user.entrySet()));
        String folder = "$APPDIR" + File.separator + NEW + File.separator;
        assertEquals(
                List.of(
                        "[Application]",
                        "app.runtime=" + folder + "runtime",
                        "app.classpath=" + folder + "app\\spawnkeeper-1.3.0.jar",
                        "app.mainclass=io.github.justedlev.spawnkeeper.SpawnkeeperLauncher",
                        "app.classpath=" + folder + "app\\lib\\library.jar",
                        "",
                        "[JavaOptions]",
                        // The data stays in the same folder.
                        "java-options=-Dspawnkeeper.portable=$ROOTDIR"
                ), configuration().lines().toList()
        );
        assertEquals(1, started.size());
        Map<String, String> environment = started.getFirst().environment();
        assertEquals(NEW, environment.get(UpdateHelper.VERSION));
        assertFalse(environment.containsKey("SPAWNKEEPER_UPDATE_FILE"));
    }

    @Test
    void deletesOldVersionsAfterTheNewOneHasStarted() throws Exception {
        AppUpdater updater = updater(PackageType.ZIP, OLD);
        Map<String, String> expected = new TreeMap<>(addUserFiles());
        updater.prepare(release(PackageType.ZIP, NEW, TestImage.zip(NEW)), IGNORED).install();
        PortableVersions versions = new PortableVersions(AppImage.in(root, true), true);
        Map<String, String> installed = TestImage.contents(root);

        // The old version is still running, so its files are needed.
        versions.cleanUp(root.resolve("runtime"), List.of());
        assertTrue(TestImage.contents(root).containsKey("runtime/release"));

        // A server uses the Java of the old version.
        versions.cleanUp(root.resolve("app/1.3.0/runtime"), List.of(root.resolve("runtime/bin/java.exe")));
        assertTrue(TestImage.contents(root).containsKey("runtime/release"));
        assertFalse(TestImage.contents(root).containsKey("app/spawnkeeper-1.2.0.jar"));

        versions.cleanUp(root.resolve("app/1.3.0/runtime"), List.of(root.resolve("java/bin/java")));
        installed.entrySet().stream()
                .filter(file -> file.getKey().startsWith("app/1.3.0/"))
                .forEach(file -> expected.put(file.getKey(), file.getValue()));
        expected.put("app/Spawnkeeper.cfg", installed.get("app/Spawnkeeper.cfg"));
        expected.put("Spawnkeeper.exe", "launcher " + OLD);
        assertEquals(expected, TestImage.contents(root));

        // The next update replaces the folder of this one.
        updater.prepare(release(PackageType.ZIP, "1.10.0", TestImage.zip("1.10.0")), IGNORED).install();
        assertTrue(configuration().contains("spawnkeeper-1.10.0.jar"));
        versions.cleanUp(root.resolve("app/1.10.0/runtime"), List.of());
        assertFalse(Files.exists(root.resolve("app/1.3.0")));
        assertTrue(Files.exists(root.resolve("app/1.10.0/app/spawnkeeper-1.10.0.jar")));
        assertFalse(Files.exists(root.resolve("app/update")));
    }

    @Test
    void deletesUnfinishedUpdate() throws Exception {
        updater(PackageType.ZIP, OLD);
        Map<String, String> before = TestImage.contents(root);
        // Left there if the computer was turned off during an update.
        Files.createDirectories(root.resolve("app/update/new"));
        Files.writeString(root.resolve("app/update/new/part"), "part");
        Files.createDirectories(root.resolve("app/1.3.0/app"));
        Files.writeString(root.resolve("app/1.3.0/app/part"), "part");
        new PortableVersions(AppImage.in(root, true), true).cleanUp(root.resolve("runtime"), List.of());
        assertEquals(before, TestImage.contents(root));
        assertFalse(Files.exists(root.resolve("app/1.3.0")));
    }

    @Test
    void deletesUpdateThatIsNotWanted() throws Exception {
        AppUpdater updater = updater(PackageType.ZIP, OLD);
        Map<String, String> before = TestImage.contents(root);
        updater.prepare(release(PackageType.ZIP, NEW, TestImage.zip(NEW)), IGNORED).discard();
        assertEquals(before, TestImage.contents(root));
        assertFalse(Files.exists(root.resolve("app/1.3.0")));
    }

    @Test
    void refusesDamagedDownload() throws Exception {
        AppUpdater updater = updater(PackageType.ZIP, OLD);
        Map<String, String> before = TestImage.contents(root);
        Release release = release(PackageType.ZIP, NEW, TestImage.zip(NEW));
        service.serve("/" + PackageType.ZIP.fileName(NEW), TestImage.zip("6.6.6"));
        assertEquals(
                "error.download.checksum",
                assertThrows(UserException.class, () -> updater.prepare(release, IGNORED)).key()
        );
        assertEquals(before, TestImage.contents(root));
        assertFalse(Files.exists(root.resolve("app/update")));
    }

    @Test
    void refusesIncompleteVersion() throws Exception {
        AppUpdater updater = updater(PackageType.ZIP, OLD);
        Map<String, String> before = TestImage.contents(root);
        Path incomplete = temporary.resolve("incomplete");
        TestImage.create(incomplete, NEW, true);
        Files.delete(incomplete.resolve("app/lib/library.jar"));
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(content)) {
            for (Map.Entry<String, String> file : TestImage.contents(incomplete).entrySet()) {
                zip.putNextEntry(new ZipEntry("Spawnkeeper/" + file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        Release release = release(PackageType.ZIP, NEW, content.toByteArray());
        assertEquals(
                "error.update.incomplete",
                assertThrows(UserException.class, () -> updater.prepare(release, IGNORED)).key()
        );
        assertEquals(before, TestImage.contents(root));
    }

    @Test
    void cancelingLeavesNothing() throws Exception {
        AppUpdater updater = updater(PackageType.ZIP, OLD);
        Map<String, String> before = TestImage.contents(root);
        Release release = release(PackageType.ZIP, NEW, TestImage.zip(NEW));
        assertThrows(
                CancellationException.class, () -> updater.prepare(
                        release, progress(() -> {
                            throw new CancellationException();
                        })
                )
        );
        assertEquals(before, TestImage.contents(root));
        // The dialog interrupts the thread.
        assertThrows(
                IOException.class,
                () -> updater.prepare(release, progress(() -> Thread.currentThread().interrupt()))
        );
        Thread.interrupted();
        assertEquals(before, TestImage.contents(root));
    }

    /**
     * Windows has another tar program, and never needs these archives.
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void updatesPortableVersionForLinux() throws Exception {
        AppUpdater updater = updater(PackageType.TAR_GZ, OLD);
        Path next = temporary.resolve("next/Spawnkeeper");
        TestImage.create(next, NEW, false);
        Path archive = temporary.resolve("archive.tar.gz");
        assertEquals(
                0, new ProcessBuilder(
                        "tar", "-czf", archive.toString(), "-C", next.getParent().toString(), "Spawnkeeper"
                ).start().waitFor()
        );
        PreparedUpdate update =
                updater.prepare(release(PackageType.TAR_GZ, NEW, Files.readAllBytes(archive)), IGNORED);
        update.install();
        String configuration = Files.readString(root.resolve("lib/app/Spawnkeeper.cfg"));
        assertTrue(configuration.contains("app.runtime=$APPDIR/1.3.0/runtime\n"));
        assertTrue(configuration.contains("app.classpath=$APPDIR/1.3.0/app/lib/library.jar\n"));
        assertEquals("java " + NEW, Files.readString(root.resolve("lib/app/1.3.0/runtime/lib/libjli.so")));
        new PortableVersions(AppImage.in(root, false), false)
                .cleanUp(root.resolve("lib/app/1.3.0/runtime"), List.of());
        assertFalse(Files.exists(root.resolve("lib/runtime")));
    }

    @Test
    void startsWindowsInstallerAfterClosing() throws Exception {
        AppUpdater updater = updater(PackageType.EXE, OLD);
        Map<String, String> before = TestImage.contents(root);
        PreparedUpdate update = updater.prepare(release(PackageType.EXE, NEW, new byte[]{1, 2, 3}), IGNORED);
        assertEquals(NEW, update.version());
        assertTrue(update.install());
        Map<String, String> environment = started.getFirst().environment();
        Path file = Path.of(environment.get("SPAWNKEEPER_UPDATE_FILE"));
        assertEquals("Spawnkeeper-1.3.0.exe", file.getFileName().toString());
        assertEquals(3, Files.size(file));
        assertEquals(root.resolve("Spawnkeeper.exe").toString(), environment.get("SPAWNKEEPER_UPDATE_LAUNCHER"));
        assertEquals(before, TestImage.contents(root));
        update.discard();
        assertFalse(Files.exists(file.getParent()));
    }

    @Test
    void reportsThatNewVersionMustBeStartedByHand() throws Exception {
        Path launcher = TestImage.create(root, OLD, true);
        AppUpdater updater = new AppUpdater(
                PackageType.ZIP, launcher, new ReleaseDownload(Duration.ofSeconds(10)), program -> {
            throw new IOException("There is no such program");
        }
        );
        assertFalse(updater.prepare(release(PackageType.ZIP, NEW, TestImage.zip(NEW)), IGNORED).install());
        assertTrue(configuration().contains("spawnkeeper-1.3.0.jar"));
    }

    @Test
    void offersOnlyTheFileOfThisInstallation() throws Exception {
        Release release = release(PackageType.EXE, NEW, new byte[]{1});
        assertTrue(updater(PackageType.EXE, OLD).fileOf(release).isPresent());
        assertEquals(Optional.empty(), updater(PackageType.ZIP, OLD).fileOf(release));
        assertEquals(
                "error.update.missing", assertThrows(
                        UserException.class, () -> updater(PackageType.ZIP, OLD).prepare(release, IGNORED)
                ).key()
        );
    }

    @ParameterizedTest
    @CsvSource({
            "exe,Spawnkeeper-1.2.0.exe",
            "deb,spawnkeeper_1.2.0_amd64.deb",
            "rpm,spawnkeeper-1.2.0-1.x86_64.rpm",
            "zip,Spawnkeeper-1.2.0-portable-windows.zip",
            "tar.gz,Spawnkeeper-1.2.0-portable-linux.tar.gz"
    })
    void knowsFileNamesOfReleases(String type, String name) {
        assertEquals(name, PackageType.of(type).orElseThrow().fileName(OLD));
    }

    @Test
    void choosesPackageManager() {
        assertEquals(
                List.of("pkexec", "apt-get", "-o", "DPkg::Lock::Timeout=60", "install", "-y", "/tmp/a.deb"),
                AppUpdater.installCommand(PackageType.DEB, "/tmp/a.deb", List.of("apt-get", "dpkg", "rpm"))
        );
        assertEquals(
                List.of("pkexec", "rpm", "-U", "/tmp/a.rpm"),
                AppUpdater.installCommand(PackageType.RPM, "/tmp/a.rpm", List.of("apt-get", "rpm"))
        );
        assertEquals(
                List.of("pkexec", "dnf", "install", "-y", "/tmp/a.rpm"),
                AppUpdater.installCommand(PackageType.RPM, "/tmp/a.rpm", List.of("dnf", "rpm"))
        );
        assertEquals(List.of(), AppUpdater.installCommand(PackageType.DEB, "/tmp/a.deb", List.of("rpm")));
    }

    @Test
    void noticesFailedUpdate() {
        Map<String, String> environment = Map.of(UpdateHelper.VERSION, NEW, UpdateHelper.CODE, "126");
        assertEquals(Optional.of(NEW), AppUpdater.failedVersion(environment, OLD));
        assertEquals(Optional.empty(), AppUpdater.failedVersion(environment, NEW));
        assertEquals(Optional.of(NEW), AppUpdater.failedVersion(Map.of(UpdateHelper.VERSION, NEW), OLD));
        assertEquals(Optional.empty(), AppUpdater.failedVersion(Map.of(), OLD));
        assertEquals(Optional.empty(), AppUpdater.failedVersion(Map.of(UpdateHelper.VERSION, "%s"), OLD));
    }
}
