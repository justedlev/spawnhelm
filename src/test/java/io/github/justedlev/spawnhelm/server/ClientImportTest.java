package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.PropertiesFile;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.mods.local.ClientScan;
import io.github.justedlev.spawnhelm.mods.local.GameSetup;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.ModFile;
import io.github.justedlev.spawnhelm.mods.local.TestMods;
import io.github.justedlev.spawnhelm.worlds.ClientContent;
import io.github.justedlev.spawnhelm.worlds.ClientWorld;
import io.github.justedlev.spawnhelm.worlds.TestWorlds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Creates servers from small clients, with an imitation of the download.
 */
@Timeout(60)
class ClientImportTest {

    private static final String BOTH = "\"environment\": \"*\"";

    @TempDir
    Path temporary;

    private Path client;
    private Path target;
    private ServerManager manager;
    private static final ServerSource.Build BUILD = new ServerSource.Build("0.16.9", true, true, null);

    private final Source source = new Source();

    /**
     * Provides a server without a download. The action runs before it is complete.
     */
    private static final class Source implements ServerSource {

        private interface Action {
            void run() throws IOException, InterruptedException;
        }

        private int downloads;
        /**
         * Name of the file that starts the server. Null for the downloaded one.
         */
        private String serverFile;
        private Action action = () -> {
        };

        @Override
        public List<Version> versions() {
            return List.of();
        }

        @Override
        public Download download(Version version, Build build, Path directory, Progress progress)
                throws IOException, InterruptedException {
            downloads++;
            assertEquals(BUILD, build);
            progress.accept(0.5);
            Path jar = FakeServer.createJar(directory);
            action.run();
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            progress.installing();
            return new Download(serverFile == null ? jar : jar.resolveSibling(serverFile), 21);
        }
    }

    /**
     * Remembers the steps, and cancels at one of them.
     */
    private static final class Steps implements ClientImport.Steps {

        private final List<String> seen = new ArrayList<>();
        private String canceled;
        private TransferProgress onCopy = share -> {
        };

        @Override
        public void accept(double share) throws IOException {
            String step = seen.isEmpty() ? "checking" : seen.getLast();
            if (step.equals(canceled)) {
                throw new InterruptedIOException("Canceled");
            }
            if (step.equals("copying")) {
                onCopy.accept(share);
            }
        }

        @Override
        public void downloading() {
            seen.add("downloading");
        }

        @Override
        public void installing() {
            seen.add("installing");
        }

        @Override
        public void copying() {
            seen.add("copying");
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        client = temporary.resolve("client");
        target = temporary.resolve("servers/Survival");
        manager = new ServerManager(AppStorage.inHome(temporary.resolve("home")), Configuration.defaults().servers());
        TestMods.fabricLog(client, "1.21.4");
        Files.writeString(client.resolve("options.txt"), "");
        TestMods.fabric(client.resolve("mods"), "both", BOTH);
        TestMods.fabric(client.resolve("mods"), "client", "\"environment\": \"client\"");
        TestWorlds.write(client.resolve("saves/World"), TestWorlds.level("My world", "1.21.4"));
        TestWorlds.makeOld(client);
    }

    private ClientWorld world() throws Exception {
        return ClientContent.of(client).worlds().getFirst();
    }

    private List<ModFile> mods() throws Exception {
        return ClientScan.of(client, new GameSetup(Loader.FABRIC, "1.21.4")).recommended();
    }

    private ClientImport work(String version, ClientWorld world) throws Exception {
        return new ClientImport(client, source, new ServerSource.Version(version, true, null), BUILD, mods(), world);
    }

    private ClientImport.Result create(String version, Steps steps) throws Exception {
        return work(version, world()).create(manager, "Survival", target, steps);
    }

    private Map<String, String> properties() throws IOException {
        return Map.copyOf(PropertiesFile.read(target.resolve("server.properties")));
    }

    /**
     * Neither the list nor the disk has anything of a server that was not completed.
     */
    private void assertNothingCreated() throws Exception {
        assertEquals(List.of(), manager.servers());
        assertFalse(Files.exists(target.getParent()));
    }

    private String refusal(ClientImport work) {
        return assertThrows(UserException.class, () -> work.create(manager, "Survival", target, new Steps())).key();
    }

    @Test
    void createsServerWithModsAndWorld() throws Exception {
        Map<Path, TestWorlds.FileState> before = TestWorlds.state(client);
        Steps steps = new Steps();
        ClientImport.Result result = create("1.21.4", steps);

        assertEquals(List.of("downloading", "installing", "copying"), steps.seen);
        assertEquals(List.of(result.server()), manager.servers());
        assertEquals("Survival", result.server().profile().name());
        assertEquals(target, result.server().profile().directoryPath());
        assertEquals(21, result.javaVersion());
        assertEquals(
                Map.of(
                        "level-name",
                        "world",
                        "level-seed",
                        "-42",
                        "gamemode",
                        "creative",
                        "difficulty",
                        "hard",
                        "hardcore",
                        "false"
                ),
                properties()
        );
        assertEquals("blocks", Files.readString(target.resolve("world/region/r.0.0.mca")));
        assertFalse(Files.exists(target.resolve("world/session.lock")));
        assertTrue(Files.exists(target.resolve("mods/both.jar")));
        assertFalse(Files.exists(target.resolve("mods/client.jar")));
        // Only the user can accept it, and only a start would create other files.
        assertFalse(Files.exists(target.resolve("eula.txt")));
        assertEquals(ServerState.STOPPED, result.server().process().state());
        assertEquals(before, TestWorlds.state(client));
    }

    @Test
    void takesOverMemoryOfForge() throws Exception {
        source.serverFile = "run.sh";
        source.action = () -> Files.writeString(target.resolve("user_jvm_args.txt"), "-Xms3G -Xmx4G");
        ServerProfile profile = create("1.21.4", new Steps()).server().profile();
        assertEquals("run.sh", profile.jarName());
        assertEquals(3072, profile.minRamMb());
        assertEquals(4096, profile.maxRamMb());
    }

    @Test
    void createsServerWithoutWorld() throws Exception {
        work("1.21.4", null).create(manager, "Survival", target, new Steps());
        assertFalse(Files.exists(target.resolve("world")));
        assertFalse(Files.exists(target.resolve("server.properties")));
        assertTrue(Files.exists(target.resolve("mods/both.jar")));
    }

    /**
     * Servers before Minecraft 1.14 only understand numbers, and hardcore needs the highest difficulty.
     */
    @Test
    void writesSettingsForOldServer() throws Exception {
        Map<String, Object> level = TestWorlds.level("Old", "1.12.2");
        level.put("hardcore", (byte) 1);
        level.put("Difficulty", (byte) 1);
        TestWorlds.write(client.resolve("saves/World"), level);
        create("1.12.2", new Steps());
        assertEquals("3", properties().get("difficulty"));
        assertEquals("1", properties().get("gamemode"));
        assertEquals("true", properties().get("hardcore"));
    }

    @Test
    void leavesUnknownSettingsToServer() throws Exception {
        TestWorlds.write(client.resolve("saves/World"), Map.of("LevelName", "Unknown"));
        create("1.21.4", new Steps());
        assertEquals(Map.of("level-name", "world", "hardcore", "false"), properties());
    }

    @Test
    void choosesFreePort() throws Exception {
        Path other = Files.createDirectory(temporary.resolve("Other"));
        manager.add(ServerProfile.create("Other", FakeServer.createJar(other)));
        create("1.21.4", new Steps());
        assertEquals("25566", properties().get("server-port"));
    }

    @Test
    void refusesOpenWorldBeforeDownload() throws Exception {
        ClientImport work = work("1.21.4", world());
        try (
                FileChannel channel = FileChannel.open(
                        client.resolve("saves/World/session.lock"),
                        StandardOpenOption.WRITE
                );
                FileLock lock = channel.lock()
        ) {
            assertEquals("error.world.open", refusal(work));
            assertTrue(lock.isValid());
        }
        assertEquals(0, source.downloads);
        assertNothingCreated();
    }

    @Test
    void refusesWorldThatWasOpenedDuringDownload() throws Exception {
        try (
                FileChannel channel = FileChannel.open(
                        client.resolve("saves/World/session.lock"),
                        StandardOpenOption.WRITE
                )
        ) {
            source.action = channel::lock;
            assertEquals("error.world.open", refusal(work("1.21.4", world())));
        }
        assertNothingCreated();
    }

    /**
     * Minecraft before 1.16 does not lock the world.
     */
    @Test
    void refusesWorldThatChangesDuringCopy() throws Exception {
        ClientImport work = work("1.21.4", world());
        Steps steps = new Steps();
        steps.onCopy = share -> {
            if (share > 0) {
                Files.writeString(client.resolve("saves/World/region/r.0.0.mca"), "more blocks");
            }
        };
        UserException error = assertThrows(UserException.class, () -> work.create(manager, "Survival", target, steps));
        assertEquals("error.world.changed", error.key());
        assertNothingCreated();
    }

    @Test
    void leavesNothingWhenCanceled() throws Exception {
        Map<Path, TestWorlds.FileState> before = TestWorlds.state(client);
        for (String step : List.of("checking", "copying")) {
            Steps steps = new Steps();
            steps.canceled = step;
            assertThrows(InterruptedIOException.class, () -> create("1.21.4", steps), step);
            assertNothingCreated();
        }
        Steps steps = new Steps();
        steps.canceled = "downloading";
        assertThrows(InterruptedException.class, () -> create("1.21.4", steps));
        assertNothingCreated();
        assertEquals(before, TestWorlds.state(client));
    }

    @Test
    void leavesNothingAfterFailedDownload() throws Exception {
        source.action = () -> {
            throw new IOException("No connection");
        };
        assertThrows(IOException.class, () -> create("1.21.4", new Steps()));
        assertNothingCreated();
    }

    @Test
    void refusesFolderOfClient() throws Exception {
        Map<Path, TestWorlds.FileState> before = TestWorlds.state(client);
        for (String folder : List.of("Server", "saves/Server", "mods/Server", "saves/World/Server")) {
            target = client.resolve(folder);
            assertEquals("error.client.location", refusal(work("1.21.4", world())), folder);
            assertEquals("error.client.location", refusal(work("1.21.4", null)), folder);
        }
        assertEquals(0, source.downloads);
        assertEquals(before, TestWorlds.state(client));
    }

    /**
     * The folder around copied worlds can be anything, for example the home folder.
     */
    @Test
    void acceptsFolderBesideCopiedWorlds() throws Exception {
        Files.delete(client.resolve("options.txt"));
        target = client.resolve("servers/Survival");
        create("1.21.4", new Steps());
        assertEquals(1, manager.servers().size());
    }

    @Test
    void refusesModThatIsGone() throws Exception {
        ClientImport work = work("1.21.4", null);
        Files.delete(client.resolve("mods/both.jar"));
        assertEquals("error.mods.gone", refusal(work));
        assertNothingCreated();
    }
}
