package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.KeyFile;
import io.github.justedlev.spawnhelm.files.LogFile;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.mods.catalog.ModCatalog.SearchResult;
import io.github.justedlev.spawnhelm.mods.catalog.ServerMods.Overview;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.TestMods;
import io.github.justedlev.spawnhelm.server.Server;
import io.github.justedlev.spawnhelm.server.ServerManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Modrinth and CurseForge together, and CurseForge alone.
 */
class SeveralSourcesTest {

    private static final ModTarget TARGET = new ModTarget(Loader.FABRIC, "1.21.1");
    private static final Set<ModSource> ALL = Set.of(ModSource.values());
    private static final int REQUIRED = 3;
    private static final int INCOMPATIBLE = 5;
    private static final String REPOSITORY = "https://github.com/someone/library";

    @TempDir
    Path directory;

    private FakeModrinth modrinth;
    private FakeCurseForge curseForge;
    private ModSources sources;
    private ServerMods service;
    private ServerManager manager;
    private Server server;
    private Path mods;

    @BeforeEach
    void setUp() throws Exception {
        modrinth = new FakeModrinth();
        curseForge = new FakeCurseForge();
        sources = new ModSources(new KeyFile(directory.resolve("curseforge.key")));
        sources.key().save(FakeCurseForge.KEY);
        sources.enable(ALL);
        service = new ServerMods(new ModCatalog(
                sources,
                Map.of(
                        ModSource.MODRINTH,
                        modrinth.source(Duration.ofSeconds(30)),
                        ModSource.CURSEFORGE,
                        curseForge.source(sources)
                )
        ));
        Path files = Files.createDirectory(directory.resolve("server"));
        mods = Files.createDirectory(files.resolve("mods"));
        manager = new ServerManager(AppStorage.inHome(directory), Configuration.defaults().servers());
        server = manager.add(ServerProfile.create("Test", ModTargetTest.launcher(files, "1.21.1")));
    }

    @AfterEach
    void tearDown() {
        modrinth.close();
        curseForge.close();
    }

    @Test
    void installsUpdatesAndRemovesModsOfCurseForge() throws Exception {
        sources.enable(Set.of(ModSource.CURSEFORGE));
        curseForge.file(101, 10).needs(20, REQUIRED).needs(30, 2);
        curseForge.file(102, 10).with("releaseType", 2);
        curseForge.file(103, 10).with("gameVersions", List.of("1.20.1", "Fabric"));
        curseForge.file(104, 10).with("gameVersions", List.of("1.21.1", "Forge"));
        curseForge.file(201, 20);

        InstallPlan plan = install(curse(10));
        assertEquals(List.of("101", "201"), ids(plan));
        assertEquals(List.of(false, true), plan.changes().stream().map(InstallPlan.Change::dependency).toList());
        assertEquals("Mod 20", plan.changes().get(1).title());
        apply(plan);
        assertEquals(List.of("mod-101.jar", "mod-201.jar"), ModFolderTest.names(mods));
        assertEquals("content of 101", Files.readString(mods.resolve("mod-101.jar")));

        curseForge.file(105, 10);
        Overview overview = service.load(server);
        assertNull(overview.problem());
        assertEquals(List.of("Mod 10", "Mod 20"), overview.mods().stream().map(InstalledMod::title).toList());
        assertEquals(
                List.of("Mod 10"),
                ServerMods.dependents(overview, overview.mods().get(1)).stream().map(InstalledMod::title).toList()
        );
        assertEquals(1, overview.updates().size());
        apply(service.planUpdate(overview, overview.mods()));
        assertEquals(List.of("mod-105.jar", "mod-201.jar"), ModFolderTest.names(mods));

        service.remove(server, service.load(server).mods().get(0));
        assertEquals(List.of("mod-201.jar"), ModFolderTest.names(mods));
        assertEquals(List.of(), modrinth.requests);
    }

    /**
     * The HTTP client of Java would send the key to every address of a redirect.
     */
    @Test
    void sendsKeyOnlyWhereItIsNeeded() throws Exception {
        curseForge.file(101, 10);
        modrinth.version("a1", "A");
        service.catalog().search(TARGET, "", ALL);
        apply(install(curse(10), FakeModrinth.project("A")));
        assertFalse(curseForge.apiRequests.isEmpty());
        assertTrue(curseForge.apiRequests.stream().allMatch(request -> request.endsWith(" " + FakeCurseForge.KEY)));
        assertEquals(List.of("/files/101/mod [101].jar " + FakeCurseForge.KEY), curseForge.edgeRequests);
        assertEquals(List.of("/files/101/mod [101].jar null"), curseForge.storageRequests);
    }

    @Test
    void sendsNothingToSourceThatIsTurnedOff() throws Exception {
        curseForge.file(101, 10);
        modrinth.version("a1", "A");
        put("a1");
        sources.enable(Set.of(ModSource.MODRINTH));
        service.load(server);
        assertEquals(1, service.catalog().search(TARGET, "", ALL).projects().size());
        assertProblem("error.catalog.source-off", () -> install(curse(10)));
        assertEquals(List.of(), curseForge.apiRequests);

        InstallPlan plan = installable(curse(10));
        sources.enable(Set.of(ModSource.MODRINTH));
        assertProblem("error.catalog.source-off", () -> apply(plan));
        assertEquals(List.of(), curseForge.edgeRequests);

        sources.enable(Set.of());
        modrinth.requests.clear();
        curseForge.apiRequests.clear();
        assertProblem("error.catalog.no-sources", () -> service.catalog().search(TARGET, "", ALL));
        Overview overview = service.load(server);
        assertEquals("error.catalog.no-sources", assertInstanceOf(UserException.class, overview.problem()).key());
        assertEquals(List.of("a1.jar"), overview.mods().stream().map(InstalledMod::title).toList());
        assertEquals(List.of(), modrinth.requests);
        assertEquals(List.of(), curseForge.apiRequests);
    }

    @Test
    void showsModOfSeveralSourcesOnce() throws Exception {
        modrinth.version("l1", "L");
        modrinth.version("a1", "A");
        modrinth.titles.put("L", "Library");
        modrinth.repositories.put("L", REPOSITORY + "/");
        modrinth.titles.put("A", "Same name");
        modrinth.repositories.put("A", "https://github.com/someone/a");
        curseForge.mod(10, "Same name", "https://github.com/other/a");
        curseForge.mod(20, "LIBRARY", "https://www.github.com/Someone/Library.git");
        // Another mod from the same repository.
        curseForge.mod(30, "Library addon", REPOSITORY);

        SearchResult found = service.catalog().search(TARGET, "lib", ALL);
        assertEquals(Map.of(), found.failures());
        assertEquals(
                List.of(FakeModrinth.id("L"), FakeCurseForge.id(10), FakeModrinth.id("A"), FakeCurseForge.id(30)),
                found.projects().stream().map(ModProject::id).toList()
        );
        assertEquals(List.of(FakeCurseForge.id(20)), found.projects().get(0).others());
        assertEquals("lib", curseForge.searches.get(0).get("searchFilter"));
        assertEquals("4", curseForge.searches.get(0).get("modLoaderType"));
        assertEquals("1.21.1", curseForge.searches.get(0).get("gameVersion"));

        put("l1");
        InstalledMod library = service.load(server).mods().get(0);
        assertEquals(List.of(true, false, false, false), found.projects().stream().map(library::is).toList());
    }

    @Test
    void searchesInOneSource() throws Exception {
        modrinth.version("a1", "A");
        curseForge.mod(10, "Mod", "");
        SearchResult found = service.catalog().search(TARGET, "", Set.of(ModSource.CURSEFORGE));
        assertEquals(List.of(FakeCurseForge.id(10)), found.projects().stream().map(ModProject::id).toList());
        assertEquals(List.of(), modrinth.requests);
    }

    @Test
    void keepsResultsIfOneSourceFails() throws Exception {
        modrinth.version("a1", "A");
        curseForge.file(101, 10);
        put("a1");
        put("101");
        put("own");

        curseForge.status = 500;
        SearchResult found = service.catalog().search(TARGET, "", ALL);
        assertEquals(List.of(FakeModrinth.id("A")), found.projects().stream().map(ModProject::id).toList());
        assertEquals(Set.of(ModSource.CURSEFORGE), found.failures().keySet());
        curseForge.apiRequests.clear();
        Overview overview = service.load(server);
        assertNull(overview.problem());
        assertEquals(Set.of(ModSource.CURSEFORGE), overview.failures().keySet());
        assertEquals(List.of("101.jar", "Mod A", "own.jar"), titles(overview));
        // It is not asked again for the titles and the updates.
        assertEquals(1, curseForge.apiRequests.size());

        curseForge.status = 200;
        modrinth.status = 500;
        found = service.catalog().search(TARGET, "", ALL);
        assertEquals(List.of(FakeCurseForge.id(10)), found.projects().stream().map(ModProject::id).toList());
        assertEquals(List.of("Mod 10", "a1.jar", "own.jar"), titles(service.load(server)));

        curseForge.status = 500;
        assertThrows(IOException.class, () -> service.catalog().search(TARGET, "", ALL));
        overview = service.load(server);
        assertInstanceOf(IOException.class, overview.problem());
        assertEquals(List.of("101.jar", "a1.jar", "own.jar"), titles(overview));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void explainsRefusedKey(int status) throws Exception {
        curseForge.status = status;
        try (LogFile log = LogFile.start(directory.resolve("log"))) {
            Exception failure = service.catalog().search(TARGET, "", ALL).failures().get(ModSource.CURSEFORGE);
            assertEquals("error.catalog.key-refused", assertInstanceOf(UserException.class, failure).key());
            assertFalse(log.read().contains(FakeCurseForge.KEY));
        }
    }

    @Test
    void asksForMissingKey() throws Exception {
        sources.key().delete();
        Exception failure = service.catalog().search(TARGET, "", ALL).failures().get(ModSource.CURSEFORGE);
        assertEquals("error.catalog.key-missing", assertInstanceOf(UserException.class, failure).key());
        assertEquals(List.of(), curseForge.apiRequests);
    }

    /**
     * The same library has different files in both sources.
     */
    @Test
    void usesInstalledModOfOtherSource() throws Exception {
        modrinth.version("l1", "L");
        modrinth.titles.put("L", "Library");
        modrinth.repositories.put("L", REPOSITORY);
        modrinth.version("a1", "A").needs("required", "L", null);
        curseForge.mod(20, "Library", REPOSITORY);
        curseForge.file(201, 20);
        curseForge.file(101, 10).needs(20, REQUIRED);

        // Both need it, and it is installed only once.
        assertEquals(List.of("101", "a1", "201"), ids(install(curse(10), FakeModrinth.project("A"))));
        put("l1");
        InstallPlan plan = install(curse(10));
        assertEquals(List.of("101"), ids(plan));
        assertProblem("error.catalog.installed", () -> install(curse(20).withTitle("Library").withRepository(
                "github.com/someone/library"
        )));
        apply(plan);
        Overview overview = service.load(server);
        InstalledMod library = overview.mods().stream()
                .filter(mod -> mod.title().equals("Library"))
                .findFirst()
                .orElseThrow();
        assertEquals(
                List.of("Mod 10"),
                ServerMods.dependents(overview, library).stream().map(InstalledMod::title).toList()
        );
    }

    @Test
    void recognizesFileThatIsInBothSources() throws Exception {
        byte[] content = modrinth.version("a1", "A").content;
        curseForge.file(101, 10, content);
        curseForge.file(102, 10);
        curseForge.file(301, 30).needs(10, REQUIRED);
        put("a1");
        Overview overview = service.load(server);
        InstalledMod mod = overview.mods().get(0);
        assertEquals(FakeModrinth.id("A"), mod.version().projectId());
        assertTrue(mod.isProject(FakeCurseForge.id(10)));
        // Only the preferred source updates it.
        assertEquals(Map.of(), overview.updates());
        assertEquals(List.of("301"), ids(install(curse(30))));

        sources.enable(Set.of(ModSource.CURSEFORGE));
        overview = service.load(server);
        assertEquals("102", overview.update(overview.mods().get(0)).orElseThrow().id().value());
    }

    @Test
    void refusesIncompatibleModOfOtherSource() throws Exception {
        modrinth.version("l1", "L");
        modrinth.titles.put("L", "Library");
        modrinth.repositories.put("L", REPOSITORY);
        curseForge.mod(20, "Library", REPOSITORY);
        curseForge.file(101, 10).needs(20, INCOMPATIBLE);
        put("l1");
        assertProblem("error.catalog.incompatible", () -> install(curse(10)));
    }

    @Test
    void neverInstallsSameModTwice() throws Exception {
        byte[] first = TestMods.jar(Map.of("fabric.mod.json", "{\"id\": \"same\", \"version\": \"1\"}"));
        byte[] second = TestMods.jar(Map.of("fabric.mod.json", "{\"id\": \"same\", \"version\": \"2\"}"));
        curseForge.file(101, 10, first);
        Files.write(mods.resolve("own.jar"), second);
        InstallPlan plan = install(curse(10));
        UserException refused = assertThrows(UserException.class, () -> apply(plan));
        assertEquals("error.catalog.duplicate", refused.key());
        assertEquals(List.of("mod-101.jar", "own.jar"), List.of(refused.arguments()));
        assertEquals(List.of("own.jar"), ModFolderTest.names(mods));

        Files.delete(mods.resolve("own.jar"));
        apply(plan);
        // A newer version of the same mod replaces the file, so this is not a duplicate.
        curseForge.file(102, 10, second);
        Overview overview = service.load(server);
        apply(service.planUpdate(overview, overview.mods()));
        assertEquals(List.of("mod-102.jar"), ModFolderTest.names(mods));
    }

    @Test
    void offersPageIfDownloadIsNotAllowed() throws Exception {
        curseForge.file(201, 20).with("downloadUrl", null);
        curseForge.file(101, 10).needs(20, REQUIRED);
        curseForge.file(301, 30);
        PageOnlyException chosen = assertThrows(PageOnlyException.class, () -> install(curse(20)));
        assertEquals("error.catalog.page-only", chosen.key());
        assertEquals("https://www.curseforge.com/projects/20", chosen.project().page());
        PageOnlyException needed = assertThrows(PageOnlyException.class, () -> install(curse(10)));
        assertEquals(List.of("Mod 10", "Mod 20", "CurseForge"), List.of(needed.arguments()));
        assertEquals(FakeCurseForge.id(20), needed.project());

        // The user has downloaded it from the page.
        put("201");
        put("301");
        assertEquals(List.of("101"), ids(install(curse(10))));

        curseForge.file(202, 20).with("downloadUrl", "");
        curseForge.file(302, 30);
        Overview overview = service.load(server);
        InstallPlan plan = service.planUpdate(overview, overview.mods());
        assertEquals(List.of("302"), ids(plan));
        assertEquals(
                List.of(new InstallPlan.Notice("catalog.notice.page-only", List.of("Mod 20", "CurseForge"))),
                plan.notices()
        );
        assertThrows(PageOnlyException.class, () -> service.planUpdate(overview, overview.mods().subList(0, 1)));
        assertEquals(List.of(), curseForge.edgeRequests);
    }

    @Test
    void refusesDamagedAndUntrustedFiles() throws Exception {
        curseForge.file(101, 10).with("hashes", List.of(Map.of("algo", 1, "value", "0".repeat(40))));
        curseForge.file(201, 20).with("fileLength", 3);
        curseForge.file(301, 30).with("hashes", List.of(Map.of("algo", 2, "value", "0".repeat(32))));
        curseForge.file(401, 40).with("downloadUrl", "http://example.invalid/files/a.jar");
        curseForge.file(501, 50).with("isServerPack", true);
        curseForge.file(601, 60);
        for (int damaged : List.of(10, 20)) {
            InstallPlan plan = install(curse(damaged));
            assertProblem("error.download.checksum", () -> apply(plan));
        }
        for (int unusable : List.of(30, 40, 50)) {
            assertProblem("error.catalog.no-version", () -> install(curse(unusable)));
        }

        InstallPlan plan = install(curse(60));
        modrinth.version("a1", "A");
        curseForge.redirect = URI.create(modrinthAddress());
        modrinth.requests.clear();
        IOException refused = assertThrows(IOException.class, () -> apply(plan));
        assertTrue(refused.getMessage().contains("does not belong to CurseForge"), refused.getMessage());
        assertEquals(List.of(), modrinth.requests);
        assertEquals(List.of(), ModFolderTest.names(mods));
    }

    private String modrinthAddress() throws Exception {
        return service.catalog().versions(FakeModrinth.id("A"), TARGET).get(0).file().uri().resolve("/").toString();
    }

    @Test
    void doesNotTrustFingerprintAlone() throws Exception {
        // Whitespace does not change the fingerprint.
        curseForge.file(101, 10, "con tent".getBytes());
        Files.writeString(mods.resolve("a.jar"), "content");
        assertFalse(service.load(server).mods().get(0).isKnown());
        Files.writeString(mods.resolve("a.jar"), "con tent");
        assertTrue(service.load(server).mods().get(0).isKnown());
    }

    @Test
    void readsSidesAndOldFilesForForge() throws Exception {
        ModTarget old = new ModTarget(Loader.FORGE, "1.12.2");
        curseForge.file(101, 10).with("gameVersions", List.of("1.12.2"));
        curseForge.file(102, 10).with("gameVersions", List.of("1.12.2", "Forge", "Server"));
        curseForge.file(103, 10).with("gameVersions", List.of("1.12.2", "Forge", "Client", "Server"));
        curseForge.file(104, 10).with("gameVersions", List.of("1.12.2", "Forge", "Client"));
        curseForge.file(105, 10).with("gameVersions", List.of("1.20.1"));
        assertEquals(
                List.of(ModSide.CLIENT_ONLY, ModSide.UNKNOWN, ModSide.SERVER_ONLY, ModSide.UNKNOWN),
                service.catalog().versions(FakeCurseForge.id(10), old).stream().map(ModVersion::side).toList()
        );
        assertEquals(
                List.of(),
                service.catalog().versions(FakeCurseForge.id(10), new ModTarget(Loader.FORGE, "1.20.1"))
        );
    }

    @Test
    void knowsLibrariesOfQuiltInBothSources() throws Exception {
        Path launcher = ModTargetTest.quilt(directory.resolve("server"), "1.21.1");
        manager.update(server, ServerProfile.create("Test", launcher));
        modrinth.version("q1", QuiltLibraries.QUILTED_FABRIC_API).with("loaders", List.of("quilt"));
        curseForge.file(201, 306612);
        curseForge.file(101, 10).needs(306612, REQUIRED);
        assertEquals(List.of("101", "201"), ids(install(curse(10))));
        put("q1");
        assertEquals(List.of("101"), ids(install(curse(10))));
    }

    @Test
    void copiesModsOfBothSourcesToClient() throws Exception {
        modrinth.version("l1", "L").with("environment", "client_or_server");
        modrinth.titles.put("L", "Library");
        modrinth.repositories.put("L", REPOSITORY);
        curseForge.mod(20, "Library", REPOSITORY);
        curseForge.file(201, 20);
        curseForge.file(301, 30).with("gameVersions", List.of("1.21.1", "Fabric", "Client"));
        curseForge.file(401, 40).with("downloadUrl", null);
        curseForge.file(101, 10).needs(20, REQUIRED).needs(30, REQUIRED).needs(40, REQUIRED);
        put("l1");
        put("101");
        Path client = Files.createDirectories(directory.resolve("client/mods")).getParent();

        ClientSync sync = service.clientSync();
        ClientSync.Plan plan = sync.plan(server, client);
        assertEquals(
                List.of("Mod 10", "Library", "Mod 30"),
                plan.items().stream().map(ClientSync.Item::title).toList()
        );
        assertEquals(Set.of("MODRINTH:L", "CURSEFORGE:30"), plan.items().get(0).requires());
        assertEquals(
                List.of("catalog.notice.page-only"),
                plan.notices().stream().map(InstallPlan.Notice::key).toList()
        );
        sync.apply(
                server,
                plan,
                plan.items(),
                value -> {
                }
        );
        assertEquals(List.of("101.jar", "l1.jar", "mod-301.jar"), ModFolderTest.names(client.resolve("mods")));
        assertTrue(sync.plan(server, client).items().stream()
                .allMatch(item -> item.state() == ClientSync.State.PRESENT));

        curseForge.status = 500;
        assertEquals(
                List.of("catalog.notice.source-failed"),
                sync.plan(server, client).notices().stream().map(InstallPlan.Notice::key).toList()
        );
    }

    private static ModProject curse(int id) {
        return new ModProject(FakeCurseForge.id(id), "Mod " + id, "", "", 0, null, List.of());
    }

    private InstallPlan install(ModProject... projects) throws Exception {
        return service.planInstall(service.load(server), List.of(projects));
    }

    private InstallPlan installable(ModProject project) throws Exception {
        sources.enable(ALL);
        return install(project);
    }

    private void apply(InstallPlan plan) throws Exception {
        service.apply(
                server,
                plan,
                value -> {
                }
        );
    }

    private void put(String id) throws IOException {
        Files.writeString(mods.resolve(id + ".jar"), "content of " + id);
    }

    private static List<String> ids(InstallPlan plan) {
        return plan.changes().stream().map(change -> change.version().id().value()).toList();
    }

    private static List<String> titles(Overview overview) {
        return overview.mods().stream().map(InstalledMod::title).toList();
    }

    private static void assertProblem(String key, Executable action) {
        assertEquals(key, assertThrows(UserException.class, action).key());
    }
}
