package io.github.justedlev.spawnhelm.worlds;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * Writes small worlds in the format of Minecraft.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TestWorlds {

    /**
     * Something that changes if anything writes to a file, moves it, or replaces it.
     */
    public record FileState(FileTime modified, Object key, List<Byte> content) {
    }

    /**
     * The values that Minecraft 1.21.4 saves, without a player.
     */
    public static Map<String, Object> level(String name, String version) {
        Map<String, Object> level = new HashMap<>(Map.of(
                "LevelName",
                name,
                "LastPlayed",
                1_700_000_000_000L,
                "GameType",
                1,
                "hardcore",
                (byte) 0,
                "Difficulty",
                (byte) 3,
                "WorldGenSettings",
                Map.of("seed", -42L)
        ));
        level.put("Version", Map.of("Id", 4189, "Name", version, "Series", "main", "Snapshot", (byte) 0));
        return level;
    }

    /**
     * Creates a world with a few files. The {@code level} is what is in {@code Data}.
     */
    public static Path write(Path world, Map<String, ?> level) throws IOException {
        Files.createDirectories(world.resolve("region"));
        Files.writeString(world.resolve("region/r.0.0.mca"), "blocks");
        Files.write(world.resolve("session.lock"), new byte[]{(byte) 0xE2, (byte) 0x98, (byte) 0x83});
        Files.write(world.resolve("level.dat"), file(Map.of("Data", level)));
        return world;
    }

    public static byte[] file(Map<String, ?> root) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(new GZIPOutputStream(bytes))) {
            output.writeByte(10);
            output.writeUTF("");
            writeCompound(output, root);
        }
        return bytes.toByteArray();
    }

    private static void writeCompound(DataOutputStream output, Map<String, ?> values) throws IOException {
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            output.writeByte(type(entry.getValue()));
            output.writeUTF(entry.getKey());
            writeValue(output, entry.getValue());
        }
        output.writeByte(0);
    }

    private static int type(Object value) {
        return switch (value) {
            case Byte _ -> 1;
            case Short _ -> 2;
            case Integer _ -> 3;
            case Long _ -> 4;
            case Float _ -> 5;
            case Double _ -> 6;
            case byte[] _ -> 7;
            case String _ -> 8;
            case List<?> _ -> 9;
            case Map<?, ?> _ -> 10;
            case int[] _ -> 11;
            case long[] _ -> 12;
            default -> throw new IllegalArgumentException(value.toString());
        };
    }

    @SuppressWarnings("unchecked")
    private static void writeValue(DataOutputStream output, Object value) throws IOException {
        switch (value) {
            case Byte number -> output.writeByte(number);
            case Short number -> output.writeShort(number);
            case Integer number -> output.writeInt(number);
            case Long number -> output.writeLong(number);
            case Float number -> output.writeFloat(number);
            case Double number -> output.writeDouble(number);
            case byte[] items -> {
                output.writeInt(items.length);
                output.write(items);
            }
            case String text -> output.writeUTF(text);
            case List<?> items -> {
                output.writeByte(items.isEmpty() ? 0 : type(items.getFirst()));
                output.writeInt(items.size());
                for (Object item : items) {
                    writeValue(output, item);
                }
            }
            case Map<?, ?> compound -> writeCompound(output, (Map<String, ?>) compound);
            case int[] items -> {
                output.writeInt(items.length);
                for (int item : items) {
                    output.writeInt(item);
                }
            }
            case long[] items -> {
                output.writeInt(items.length);
                for (long item : items) {
                    output.writeLong(item);
                }
            }
            default -> throw new IllegalArgumentException(value.toString());
        }
    }

    /**
     * Gives everything in a folder an old time, so that any later change is visible.
     */
    public static void makeOld(Path folder) throws IOException {
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.toList()) {
                Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2024-01-02T03:04:05Z")));
            }
        }
    }

    /**
     * Returns everything in a folder, to find out whether something has changed it.
     */
    public static Map<Path, FileState> state(Path folder) throws IOException {
        Map<Path, FileState> state = new TreeMap<>();
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.toList()) {
                byte[] content = Files.isRegularFile(file) ? Files.readAllBytes(file) : new byte[0];
                state.put(
                        file,
                        new FileState(
                                Files.getLastModifiedTime(file),
                                Files.readAttributes(file, BasicFileAttributes.class).fileKey(),
                                IntStream.range(0, content.length).mapToObj(i -> content[i]).toList()
                        )
                );
            }
        }
        return state;
    }
}
