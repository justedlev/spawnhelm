package io.github.justedlev.spawnhelm.worlds;

import io.github.justedlev.spawnhelm.mods.local.GameSetup;
import io.github.justedlev.spawnhelm.mods.local.Loader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * A single-player world of a Minecraft client, as described by its {@code level.dat}. Never changes the world.
 *
 * <p>Minecraft 26.1 has moved some values to other files, and has changed others. See
 * <a href="https://minecraft.wiki/w/Java_Edition_level_format">the format</a>.
 *
 * @param name       can be anything that the user has typed, without invisible characters
 * @param version    the version that saved the world, or null if it is not known. Minecraft 1.8 and earlier do not
 *                   save it.
 * @param lastPlayed null if it is not known
 * @param seed       null if it is not known
 * @param difficulty null if it is not known
 * @param gameMode   the default for new players, or null if it is not known
 * @param brands     the names of the clients that have opened the world, such as {@code fabric}, in the order in which
 *                   they did it for the first time. Empty for old worlds.
 */
public record ClientWorld(
        Path folder,
        String name,
        WorldVersion version,
        Instant lastPlayed,
        Long seed,
        Difficulty difficulty,
        GameMode gameMode,
        boolean hardcore,
        List<String> brands,
        Owner owner
) {

    static final String LEVEL = "level.dat";
    /**
     * Since Minecraft 26.1.
     */
    private static final String GENERATION = "data/minecraft/world_gen_settings.dat";
    private static final int MAX_NAME_LENGTH = 100;

    private static final String NAME = "Data.LevelName";
    private static final String LAST_PLAYED = "Data.LastPlayed";
    private static final String GAME_MODE = "Data.GameType";
    private static final String BRANDS = "Data.ServerBrands";
    private static final String VERSION = "Data.Version.Name";
    private static final String SERIES = "Data.Version.Series";
    private static final String HARDCORE = "Data.difficulty_settings.hardcore";
    private static final String DIFFICULTY = "Data.difficulty_settings.difficulty";
    private static final String OWNER = "Data.singleplayer_uuid";
    private static final String OLD_HARDCORE = "Data.hardcore";
    private static final String OLD_DIFFICULTY = "Data.Difficulty";
    private static final String OLD_PLAYER = "Data.Player";
    /**
     * Since Minecraft 1.16. Older versions use the two numbers below.
     */
    private static final String OLD_OWNER = "Data.Player.UUID";
    private static final String OLDEST_OWNER_FIRST = "Data.Player.UUIDMost";
    private static final String OLDEST_OWNER_SECOND = "Data.Player.UUIDLeast";
    /**
     * From Minecraft 1.16 to 1.21.11.
     */
    private static final String OLD_SEED = "Data.WorldGenSettings.seed";
    private static final String OLDEST_SEED = "Data.RandomSeed";
    private static final Set<String> VALUES = Set.of(
            NAME,
            LAST_PLAYED,
            GAME_MODE,
            BRANDS,
            VERSION,
            SERIES,
            HARDCORE,
            DIFFICULTY,
            OWNER,
            OLD_HARDCORE,
            OLD_DIFFICULTY,
            OLD_PLAYER,
            OLD_OWNER,
            OLDEST_OWNER_FIRST,
            OLDEST_OWNER_SECOND,
            OLD_SEED,
            OLDEST_SEED
    );
    private static final String SEED = "data.seed";

    /**
     * In the order of their numbers in the game.
     */
    public enum Difficulty {PEACEFUL, EASY, NORMAL, HARD}

    /**
     * In the order of their numbers in the game.
     */
    public enum GameMode {SURVIVAL, CREATIVE, ADVENTURE, SPECTATOR}

    /**
     * What a server does with the inventory and the position of the player who owns the world. A server only reads the
     * files of the players, never the copy in {@code level.dat}, and it finds a file by the identifier of the player.
     * An upgrade to Minecraft 26.1 or later deletes that copy.
     */
    public enum Owner {
        /**
         * The world has no data about its owner, for example because nobody has played in it.
         */
        NONE,
        /**
         * The owner has a file, so the server keeps everything.
         */
        KEPT,
        /**
         * The owner has a file, but for an identifier that was made from a name. A server that checks the accounts of
         * the players gives them other identifiers.
         */
        OFFLINE,
        /**
         * Only {@code level.dat} has the data, so the server ignores it.
         */
        LOST
    }

    /**
     * @throws IOException also if the file is damaged
     */
    static ClientWorld read(Path folder) throws IOException {
        Values values = Values.read(folder.resolve(LEVEL), VALUES);
        return new ClientWorld(
                folder,
                values.text(NAME).map(ClientWorld::clean).filter(name -> !name.isEmpty())
                        .orElseGet(() -> folder.getFileName().toString()),
                values.text(VERSION).map(String::strip).filter(name -> !name.isEmpty())
                        .map(name -> new WorldVersion(name, values.text(SERIES).orElse(WorldVersion.MAIN_SERIES)))
                        .orElse(null),
                values.number(LAST_PLAYED).filter(time -> time > 0).map(Instant::ofEpochMilli).orElse(null),
                values.number(OLD_SEED)
                        .or(() -> values.number(OLDEST_SEED))
                        .or(() -> seed(folder.resolve(GENERATION)))
                        .orElse(null),
                values.text(DIFFICULTY)
                        .flatMap(name -> Stream.of(Difficulty.values())
                                .filter(item -> item.name().equalsIgnoreCase(name))
                                .findFirst())
                        .or(() -> values.item(OLD_DIFFICULTY, Difficulty.values()))
                        .orElse(null),
                values.item(GAME_MODE, GameMode.values()).orElse(null),
                values.number(HARDCORE).or(() -> values.number(OLD_HARDCORE)).filter(value -> value != 0).isPresent(),
                values.texts(BRANDS),
                owner(folder, values)
        );
    }

    /**
     * Removes the codes for colors, and characters that would change the look of the text around the name.
     */
    private static String clean(String name) {
        String clean = name.replaceAll("\u00A7.", "").replaceAll("\\p{C}", "").strip();
        return clean.length() > MAX_NAME_LENGTH ? clean.substring(0, MAX_NAME_LENGTH) : clean;
    }

    private static Optional<Long> seed(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Values.read(file, Set.of(SEED)).number(SEED);
        } catch (IOException e) {
            // The server reads the seed from the same file. Here it is only shown and written down.
            return Optional.empty();
        }
    }

    private static Owner owner(Path folder, Values values) {
        Optional<UUID> id = values.id(OWNER)
                .or(() -> values.id(OLD_OWNER))
                .or(() -> values.number(OLDEST_OWNER_FIRST)
                        .flatMap(first -> values.number(OLDEST_OWNER_SECOND).map(second -> new UUID(first, second))));
        if (id.isEmpty() && !values.has(OLD_PLAYER)) {
            return Owner.NONE;
        }
        return id.filter(owner -> Stream.of("players/data", "playerdata")
                        .anyMatch(players -> Files.isRegularFile(folder.resolve(players).resolve(owner + ".dat"))))
                // Version 3 is made from a name. The accounts have random identifiers.
                .map(owner -> owner.version() == 3 ? Owner.OFFLINE : Owner.KEPT)
                .orElse(Owner.LOST);
    }

    /**
     * The mod loader that fits the world: {@link Loader#NONE} for a world without mods.
     *
     * @param client what the client runs now, which can be different from what it ran when the world was played
     */
    public Loader suggestedLoader(GameSetup client) {
        List<Loader> used = brands.stream().map(ClientWorld::loader).flatMap(Optional::stream).toList();
        if (used.contains(client.loader())) {
            return client.loader();
        }
        if (!used.isEmpty()) {
            return used.getLast();
        }
        boolean fits = version == null || client.minecraftVersion().isEmpty()
                || version.name().equals(client.minecraftVersion());
        return fits && client.loader() != Loader.UNKNOWN ? client.loader() : Loader.NONE;
    }

    /**
     * Whether a client with mods has opened the world, so it can contain things that only exist with them.
     */
    public boolean wasModded() {
        return brands.stream().map(ClientWorld::loader).anyMatch(Optional::isPresent);
    }

    private static Optional<Loader> loader(String brand) {
        // NeoForge first, because its name contains the one of Forge. Old versions of Forge are called "fml,forge".
        return Stream.of(Loader.NEOFORGE, Loader.FORGE, Loader.QUILT, Loader.FABRIC)
                .filter(loader -> brand.toLowerCase(Locale.ROOT).contains(
                        loader.title().toLowerCase(Locale.ROOT)))
                .findFirst();
    }

    /**
     * What {@link NbtReader} has found. A value of an unexpected type counts as missing.
     */
    private record Values(Map<String, Object> values) {

        private static Values read(Path file, Set<String> wanted) throws IOException {
            try (InputStream input = Files.newInputStream(file)) {
                return new Values(NbtReader.read(input, wanted));
            }
        }

        private <T> Optional<T> value(String key, Class<T> type) {
            return Optional.ofNullable(values.get(key)).filter(type::isInstance).map(type::cast);
        }

        private boolean has(String key) {
            return values.containsKey(key);
        }

        private Optional<Long> number(String key) {
            return value(key, Long.class);
        }

        private Optional<String> text(String key) {
            return value(key, String.class);
        }

        private List<String> texts(String key) {
            return value(key, List.class).stream()
                    .flatMap(list -> ((List<?>) list).stream())
                    .map(String.class::cast)
                    .toList();
        }

        private <T> Optional<T> item(String key, T[] items) {
            return number(key)
                    .filter(index -> index >= 0 && index < items.length)
                    .map(index -> items[index.intValue()]);
        }

        private Optional<UUID> id(String key) {
            return value(key, int[].class).map(parts -> new UUID(
                    (long) parts[0] << 32 | parts[1] & 0xFFFFFFFFL,
                    (long) parts[2] << 32 | parts[3] & 0xFFFFFFFFL
            ));
        }
    }
}
