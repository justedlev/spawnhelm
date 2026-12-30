package io.github.justedlev.spawnhelm.worlds;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.mods.local.GameSetup;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.TestMods;
import io.github.justedlev.spawnhelm.worlds.ClientWorld.Difficulty;
import io.github.justedlev.spawnhelm.worlds.ClientWorld.GameMode;
import io.github.justedlev.spawnhelm.worlds.ClientWorld.Owner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads clients and their worlds.
 */
class ClientContentTest {

    private static final UUID ACCOUNT = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID OFFLINE = UUID.nameUUIDFromBytes("OfflinePlayer:A".getBytes());

    @TempDir
    Path client;
    private Path saves;

    @BeforeEach
    void createSaves() throws IOException {
        saves = Files.createDirectory(client.resolve("saves"));
    }

    private static int[] ints(UUID id) {
        long first = id.getMostSignificantBits();
        long second = id.getLeastSignificantBits();
        return new int[]{(int) (first >> 32), (int) first, (int) (second >> 32), (int) second};
    }

    private ClientWorld read(Map<String, ?> level) throws IOException {
        return ClientWorld.read(TestWorlds.write(saves.resolve("World"), level));
    }

    @Test
    void readsWorldOfMinecraft121() throws Exception {
        Map<String, Object> level = TestWorlds.level("\u00A7cMy\u202E world\n", "1.21.4");
        level.put("ServerBrands", List.of("vanilla", "fabric"));
        level.put("Player", Map.of("UUID", ints(ACCOUNT), "Inventory", List.of(Map.of("id", "minecraft:dirt"))));
        ClientWorld world = read(level);
        assertEquals(
                new ClientWorld(
                        saves.resolve("World"),
                        "My world",
                        new WorldVersion("1.21.4", "main"),
                        Instant.ofEpochMilli(1_700_000_000_000L),
                        -42L,
                        Difficulty.HARD,
                        GameMode.CREATIVE,
                        false,
                        List.of("vanilla", "fabric"),
                        Owner.LOST
                ),
                world
        );
        assertTrue(world.wasModded());
    }

    /**
     * Minecraft 26.1 keeps the seed in another file, and only the identifier of the owner.
     */
    @Test
    void readsWorldOfMinecraft26() throws Exception {
        Map<String, Object> level = new HashMap<>(Map.of(
                "LevelName",
                "New",
                "GameType",
                0,
                "Version",
                Map.of("Name", "26.1", "Series", "main"),
                "difficulty_settings",
                Map.of("difficulty", "easy", "hardcore", (byte) 1, "locked", (byte) 0),
                "singleplayer_uuid",
                ints(ACCOUNT)
        ));
        ClientWorld world = read(level);
        assertNull(world.seed());
        assertNull(world.lastPlayed());
        assertEquals(Owner.LOST, world.owner());

        Path generation = Files.createDirectories(world.folder().resolve("data/minecraft"));
        Files.write(
                generation.resolve("world_gen_settings.dat"),
                TestWorlds.file(Map.of("data", Map.of("seed", 7L), "DataVersion", 1))
        );
        Files.createDirectories(world.folder().resolve("players/data"));
        Files.createFile(world.folder().resolve("players/data/" + ACCOUNT + ".dat"));
        world = ClientWorld.read(world.folder());
        assertEquals(7L, world.seed());
        assertEquals(Difficulty.EASY, world.difficulty());
        assertEquals(GameMode.SURVIVAL, world.gameMode());
        assertTrue(world.hardcore());
        assertEquals(Owner.KEPT, world.owner());

        Files.writeString(generation.resolve("world_gen_settings.dat"), "damaged");
        assertNull(ClientWorld.read(world.folder()).seed());
    }

    /**
     * Minecraft 1.8 and earlier do not save their version.
     */
    @Test
    void readsOldWorld() throws Exception {
        ClientWorld world = read(Map.of(
                "RandomSeed",
                5L,
                "LevelName",
                " ",
                "GameType",
                9,
                "Player",
                Map.of("UUIDMost", OFFLINE.getMostSignificantBits(), "UUIDLeast", OFFLINE.getLeastSignificantBits())
        ));
        assertEquals("World", world.name());
        assertNull(world.version());
        assertNull(world.gameMode());
        assertNull(world.difficulty());
        assertEquals(5L, world.seed());
        assertEquals(Owner.LOST, world.owner());

        Files.createDirectory(world.folder().resolve("playerdata"));
        Files.createFile(world.folder().resolve("playerdata/" + OFFLINE + ".dat"));
        assertEquals(Owner.OFFLINE, ClientWorld.read(world.folder()).owner());
        assertEquals(Owner.LOST, read(Map.of("Player", Map.of("Health", 20f))).owner());
        assertEquals(Owner.NONE, read(Map.of()).owner());
    }

    @ParameterizedTest
    @CsvSource({
            "vanilla, FABRIC, 1.21.4, FABRIC",
            "vanilla, FABRIC, 1.20.1, NONE",
            "vanilla, FABRIC, '', FABRIC",
            "vanilla, UNKNOWN, '', NONE",
            "fabric, NONE, 1.21.4, FABRIC",
            "neoforge, UNKNOWN, '', NEOFORGE",
            "'fml,forge', UNKNOWN, '', FORGE",
            "quilt, FABRIC, 1.21.4, QUILT"
    })
    void suggestsLoader(String brand, Loader loader, String version, Loader expected) throws Exception {
        Map<String, Object> level = TestWorlds.level("A", "1.21.4");
        level.put("ServerBrands", List.of(brand));
        assertEquals(expected, read(level).suggestedLoader(new GameSetup(loader, version)));
    }

    @Test
    void prefersLoaderThatClientStillHas() throws Exception {
        Map<String, Object> level = TestWorlds.level("A", "1.21.4");
        level.put("ServerBrands", List.of("fabric", "quilt"));
        ClientWorld world = read(level);
        assertEquals(Loader.FABRIC, world.suggestedLoader(new GameSetup(Loader.FABRIC, "")));
        assertEquals(Loader.QUILT, world.suggestedLoader(new GameSetup(Loader.FORGE, "")));
    }

    @Test
    void listsWorldsWithLastPlayedFirst() throws Exception {
        Map<String, Object> newest = TestWorlds.level("Newest", "1.21.4");
        newest.put("LastPlayed", 1_800_000_000_000L);
        TestWorlds.write(saves.resolve("a"), TestWorlds.level("Older", "1.21.4"));
        TestWorlds.write(saves.resolve("b"), newest);
        TestWorlds.write(saves.resolve("c"), Map.of("LevelName", "Unknown"));
        TestWorlds.write(saves.resolve("damaged"), Map.of());
        Files.writeString(saves.resolve("damaged/level.dat"), "damaged");
        Files.createDirectory(saves.resolve("no world"));
        TestMods.fabricLog(client, "1.21.4");
        TestWorlds.makeOld(client);
        Map<Path, TestWorlds.FileState> before = TestWorlds.state(client);

        ClientContent content = ClientContent.of(client);
        assertEquals(List.of("Newest", "Older", "Unknown"), content.worlds().stream().map(ClientWorld::name).toList());
        assertEquals(List.of("damaged"), content.damaged());
        assertFalse(content.hasMods());
        assertEquals(new GameSetup(Loader.FABRIC, "1.21.4"), content.setup());
        assertEquals(content, ClientContent.of(saves));
        assertEquals(before, TestWorlds.state(client));
    }

    @Test
    void readsClientWithoutWorlds() throws Exception {
        Files.delete(saves);
        UserException error = assertThrows(UserException.class, () -> ClientContent.of(client));
        assertEquals("error.client.folder", error.key());

        TestMods.fabric(client.resolve("mods"), "a", "\"environment\": \"*\"");
        ClientContent content = ClientContent.of(client.resolve("mods"));
        assertEquals(client, content.folder());
        assertTrue(content.hasMods());
        assertEquals(List.of(), content.worlds());
        // Nothing but the mods tells the loader.
        assertEquals(new GameSetup(Loader.FABRIC, ""), content.setup());
    }

    @Test
    void seesOpenWorldWithoutChangingIt() throws Exception {
        Path world = TestWorlds.write(saves.resolve("World"), Map.of());
        assertFalse(WorldLock.isOpen(world));
        Path file = world.resolve("session.lock");
        try (
                FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE);
                FileLock lock = channel.lock()
        ) {
            assertTrue(WorldLock.isOpen(world));
            assertTrue(WorldLock.isOpen(world));
            assertTrue(lock.isValid());
        }
        assertFalse(WorldLock.isOpen(world));
        assertEquals("\u2603", Files.readString(file));
        Files.delete(file);
        assertFalse(WorldLock.isOpen(world));
        assertFalse(Files.exists(file));
    }
}
