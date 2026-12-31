package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.download.FakeService;
import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.files.Checksums;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Downloads from a local web server, and installs with programs that only write down how they were called.
 */
@Timeout(90)
class UpdaterTest {

    private static final byte[] PACKAGE = "package".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path temporary;

    private FakeService service;
    private Path programs;
    private Path launcher;
    private PreparedUpdate prepared;

    @BeforeEach
    void setUp() throws IOException {
        service = new FakeService();
        programs = Files.createDirectory(temporary.resolve("programs"));
        launcher = Files.createDirectories(temporary.resolve("app/bin")).resolve("Spawnhelm");
        Files.writeString(launcher, "");
    }

    @AfterEach
    void tearDown() {
        // The process would otherwise wait for the end of all tests.
        if (prepared != null) {
            prepared.discard();
        }
        service.close();
    }

    private Updater updater(PackageType type) {
        return new Updater(
                type == null ? null : new InstalledCopy(type, launcher),
                new Downloader("spawnhelm (https://github.com/justedlev/spawnhelm)", Duration.ofSeconds(10)),
                service.uri(),
                programs
        );
    }

    /**
     * Serves a file of version 1.1.0.
     */
    private Release release(PackageType type, byte[] content) {
        String name = type.fileName("1.1.0");
        service.serve("/v1.1.0/" + name, content);
        MessageDigest digest = Checksums.digest("SHA-256");
        digest.update(content);
        return new Release(
                "1.1.0",
                "",
                List.of(new Release.File(name, content.length, Checksums.finish(digest)))
        );
    }

    private PreparedUpdate prepare(PackageType type, byte[] content) throws Exception {
        Updater updater = updater(type);
        Release release = release(type, content);
        prepared = updater.prepare(
                release,
                updater.find(release).orElseThrow(),
                share -> {
                }
        );
        return prepared;
    }

    private Path program(String name, int exitCode) throws IOException {
        return Programs.create(programs, name, exitCode);
    }

    /**
     * Runs the command, like the real program after the user has entered the password.
     */
    private Path pkexec() throws IOException {
        return Programs.script(
                programs.resolve("pkexec"),
                "echo \"run $1\" > \"$0.out\"\nshift\nexec \"$@\"\n"
        );
    }

    @ParameterizedTest
    @EnumSource(PackageType.class)
    void findsOnlyFileOfThisInstallation(PackageType type) {
        List<Release.File> files = List.of(PackageType.values()).stream()
                .map(other -> new Release.File(other.fileName("1.1.0"), 1, ""))
                .toList();
        Optional<Release.File> found = updater(type).find(new Release("1.1.0", "", files));
        assertEquals(type.fileName("1.1.0"), found.orElseThrow().name());
        List<Release.File> others = files.stream().filter(file -> !file.equals(found.get())).toList();
        assertEquals(Optional.empty(), updater(type).find(new Release("1.1.0", "", others)));
        // A file of another version in the same release.
        assertEquals(Optional.empty(), updater(type).find(new Release("1.2.0", "", files)));
        assertEquals(Optional.empty(), updater(null).find(new Release("1.1.0", "", files)));
    }

    @ParameterizedTest
    @CsvSource({
            "DEB, apt-get, install -y --no-remove -o DPkg::Lock::Timeout=60",
            "RPM, dnf, install -y",
            "RPM, rpm, --upgrade --replacepkgs"
    })
    @EnabledOnOs(OS.LINUX)
    void installsPackageWithAdministratorRights(PackageType type, String manager, String options) throws Exception {
        Path pkexec = pkexec();
        Path program = program(manager, 0);
        PreparedUpdate update = prepare(type, PACKAGE);
        assertNull(Programs.arguments(pkexec));
        update.begin();
        assertEquals("--disable-internal-agent", Programs.arguments(pkexec));
        String arguments = Programs.arguments(program);
        assertTrue(arguments.startsWith(options + " /"), arguments);
        Path file = Path.of(arguments.substring(options.length() + 1));
        assertEquals(type.fileName("1.1.0"), file.getFileName().toString());
        // Nobody else can replace the file before the installation.
        assertEquals(
                "rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent()))
        );
        update.finish();
        assertFalse(Files.exists(file.getParent()));
    }

    @ParameterizedTest
    @CsvSource({"126, error.update.refused", "127, error.update.refused", "100, error.update.failed"})
    @EnabledOnOs(OS.LINUX)
    void explainsWhyPackageWasNotInstalled(int exitCode, String key) throws Exception {
        program("pkexec", exitCode);
        PreparedUpdate update = prepare(PackageType.DEB, PACKAGE);
        UserException failure = assertThrows(UserException.class, update::begin);
        assertEquals(key, failure.key());
        if (exitCode == 100) {
            assertEquals("message of pkexec", failure.arguments()[0]);
        }
        // The user can try again.
        pkexec();
        Path manager = program("apt-get", 0);
        update.begin();
        assertTrue(Programs.arguments(manager).endsWith(".deb"));
    }

    @Test
    void needsProgramThatAsksForRights() {
        assertEquals(
                "error.update.no-pkexec",
                assertThrows(UserException.class, () -> prepare(PackageType.DEB, PACKAGE)).key()
        );
    }

    /**
     * The file can change while the question before the installation is open.
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void neverInstallsChangedFile() throws Exception {
        Path pkexec = pkexec();
        Path manager = program("apt-get", 0);
        PreparedUpdate update = prepare(PackageType.DEB, PACKAGE);
        update.begin();
        Path file = Path.of(Programs.arguments(manager).replaceFirst(".* ", ""));
        update.discard();
        assertFalse(Files.exists(file));

        Files.delete(pkexec.resolveSibling("pkexec.out"));
        PackageUpdate changed = new PackageUpdate(
                new InstalledCopy(PackageType.DEB, launcher),
                "1.1.0",
                release(PackageType.DEB, PACKAGE).files().getFirst(),
                Files.writeString(Files.createDirectory(temporary.resolve("changed")).resolve("a.deb"), "other"),
                programs
        );
        assertEquals("error.update.changed", assertThrows(UserException.class, changed::begin).key());
        // The user can press the button again.
        assertEquals("error.update.changed", assertThrows(UserException.class, changed::begin).key());
        assertFalse(changed.isInstalled());
        assertNull(Programs.arguments(pkexec));
        assertFalse(Files.exists(temporary.resolve("changed")));
    }

    /**
     * The question for the password closes, and nothing is installed.
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void cancelingClosesQuestion() throws Exception {
        Path question = Programs.script(programs.resolve("pkexec"), "touch \"$0.asks\"\nexec sleep 60\n");
        Path manager = program("apt-get", 0);
        PreparedUpdate update = prepare(PackageType.DEB, PACKAGE);
        FutureTask<UserException> failure =
                new FutureTask<>(() -> assertThrows(UserException.class, update::begin));
        Thread.ofPlatform().daemon().start(failure);
        while (Files.notExists(question.resolveSibling("pkexec.asks"))) {
            Thread.sleep(20);
        }
        update.cancel();
        assertNotNull(failure.get(20, TimeUnit.SECONDS));
        assertFalse(update.isInstalled());
        assertNull(Programs.arguments(manager));
    }

    /**
     * The package manager has the rights already, so it finishes its work.
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void cancelingTooLateInstallsPackage() throws Exception {
        Path pkexec = Programs.script(
                programs.resolve("pkexec"),
                """
                trap '' TERM
                touch "$0.begun"
                while [ ! -e "$0.canceled" ]; do sleep 0.05; done
                sleep 0.5
                """
        );
        PreparedUpdate update = prepare(PackageType.DEB, PACKAGE);
        FutureTask<Void> work = new FutureTask<>(() -> {
            update.begin();
            return null;
        });
        Thread.ofPlatform().daemon().start(work);
        while (Files.notExists(pkexec.resolveSibling("pkexec.begun"))) {
            Thread.sleep(20);
        }
        assertFalse(update.isInstalled());
        update.cancel();
        Files.createFile(pkexec.resolveSibling("pkexec.canceled"));
        work.get(20, TimeUnit.SECONDS);
        assertTrue(update.isInstalled());
        update.discard();
        assertTrue(update.isInstalled());
    }

    /**
     * A server that has outlived Spawnhelm, or was started with a script.
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void waitsForOtherProgramsFromTheFolder() throws Exception {
        Path pkexec = pkexec();
        program("apt-get", 0);
        PreparedUpdate update = prepare(PackageType.DEB, PACKAGE);
        Path java = Files.copy(Path.of("/bin/sh").toRealPath(), launcher.resolveSibling("java"));
        assertTrue(java.toFile().setExecutable(true));
        Process server = new ProcessBuilder(java.toString(), "-c", "read line").start();
        try {
            assertEquals("error.update.in-use", assertThrows(UserException.class, update::begin).key());
            assertNull(Programs.arguments(pkexec));
        } finally {
            server.destroyForcibly().waitFor();
        }
        update.begin();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @EnabledOnOs(OS.LINUX)
    void preparesPortableVersion(boolean runs) throws Exception {
        Path root = temporary.resolve("app");
        Files.delete(launcher);
        FakeArchive.version("1.0.0", false).extract(root);
        String config = Files.readString(root.resolve("lib/app/Spawnhelm.cfg"));
        FakeArchive archive = FakeArchive.version("1.1.0", false);
        if (runs) {
            prepare(PackageType.PORTABLE_LINUX, archive.bytes(false));
            // Nothing is left of the download, and nothing has changed yet.
            assertFalse(Files.exists(root.resolve("versions/1.1.0/download.tmp")));
            assertEquals(config, Files.readString(root.resolve("lib/app/Spawnhelm.cfg")));
            prepared.begin();
            prepared.finish();
            assertTrue(Files.readString(root.resolve("lib/app/Spawnhelm.cfg")).contains("/versions/1.1.0/lib/app/"));
        } else {
            archive.add("lib/runtime/bin/java", "#!/bin/sh\nexit 1\n");
            assertEquals(
                    "error.update.check",
                    assertThrows(
                            UserException.class,
                            () -> prepare(PackageType.PORTABLE_LINUX, archive.bytes(false))
                    ).key()
            );
            assertEquals(config, Files.readString(root.resolve("lib/app/Spawnhelm.cfg")));
            assertFalse(Files.exists(root.resolve("versions")));
        }
    }

    @Test
    void damagedPortableDownloadChangesNothing() {
        Release release = release(PackageType.PORTABLE_LINUX, PACKAGE);
        service.serve("/v1.1.0/" + release.files().getFirst().name(), "PACKAGE".getBytes(StandardCharsets.UTF_8));
        assertEquals(
                "error.download.checksum",
                assertThrows(
                        UserException.class,
                        () -> updater(PackageType.PORTABLE_LINUX).prepare(
                                release,
                                release.files().getFirst(),
                                share -> {
                                }
                        )
                ).key()
        );
        assertFalse(Files.exists(temporary.resolve("app/versions")));
    }

    @Test
    void onlyLinuxPackagesNeedAdministrator() {
        assertTrue(updater(PackageType.DEB).needsAdministrator());
        assertTrue(updater(PackageType.RPM).needsAdministrator());
        assertFalse(updater(PackageType.EXE).needsAdministrator());
        assertFalse(updater(PackageType.PORTABLE_LINUX).needsAdministrator());
        assertFalse(updater(null).needsAdministrator());
    }
}
