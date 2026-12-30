package io.github.justedlev.spawnhelm.worlds;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class NbtReaderTest {

    private static Map<String, Object> read(byte[] file, String... wanted) throws IOException {
        return NbtReader.read(new ByteArrayInputStream(file), Set.of(wanted));
    }

    private interface Content {
        void write(DataOutputStream output) throws IOException;
    }

    /**
     * Creates a file whose compound begins with the given bytes.
     */
    private static byte[] raw(Content content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(new GZIPOutputStream(bytes))) {
            output.writeByte(10);
            output.writeUTF("");
            content.write(output);
        }
        return bytes.toByteArray();
    }

    @Test
    void readsWantedValuesAndSkipsEverythingElse() throws Exception {
        Map<String, Object> data = new HashMap<>(Map.of(
                "byte",
                (byte) -1,
                "short",
                (short) 300,
                "int",
                -70_000,
                "long",
                1L << 40,
                "text",
                "Мир",
                "texts",
                List.of("vanilla", "fabric"),
                "id",
                new int[]{1, 2, 3, 4}
        ));
        data.putAll(Map.of(
                "float",
                1f,
                "double",
                2.0,
                "bytes",
                new byte[5],
                "ints",
                new int[7],
                "longs",
                new long[3],
                "compounds",
                List.of(Map.of("a", List.of(List.of(1, 2)))),
                "empty",
                List.of(),
                "inner",
                Map.of("text", "deep", "other", Map.of("text", "deeper"))
        ));
        Map<String, Object> values = read(
                TestWorlds.file(Map.of("Data", data, "text", "outside")),
                "Data.byte",
                "Data.short",
                "Data.int",
                "Data.long",
                "Data.text",
                "Data.texts",
                "Data.id",
                "Data.inner",
                "Data.inner.text",
                "Data.missing",
                "Data.ints",
                "Data.float",
                "Data.empty"
        );
        assertArrayEquals(new int[]{1, 2, 3, 4}, (int[]) values.remove("Data.id"));
        assertEquals(
                Map.of(
                        "Data.byte",
                        -1L,
                        "Data.short",
                        300L,
                        "Data.int",
                        -70_000L,
                        "Data.long",
                        1L << 40,
                        "Data.text",
                        "Мир",
                        "Data.texts",
                        List.of("vanilla", "fabric"),
                        "Data.inner",
                        true,
                        "Data.inner.text",
                        "deep"
                ),
                values
        );
    }

    @Test
    void cutsOffLongLists() throws Exception {
        List<String> brands = IntStream.range(0, 1000).mapToObj(String::valueOf).toList();
        assertEquals(
                Map.of("a", brands.subList(0, NbtReader.MAX_LIST), "b", "after"),
                read(TestWorlds.file(Map.of("a", brands, "b", "after")), "a", "b")
        );
    }

    @Test
    void refusesDamagedFiles() throws Exception {
        byte[] file = TestWorlds.file(Map.of("Data", Map.of("LevelName", "A")));
        // Without its last bytes, a file only lacks the checksum and the end of the compression.
        for (int length = 0; length < file.length - 12; length++) {
            byte[] part = Arrays.copyOf(file, length);
            assertThrows(IOException.class, () -> read(part, "Data.LevelName"), "length " + length);
        }
        assertThrows(IOException.class, () -> read("no gzip".getBytes(), "a"));
        // A type that does not exist, a negative length, and items without a size.
        assertThrows(
                IOException.class,
                () -> read(
                        raw(output -> {
                            output.writeByte(99);
                            output.writeUTF("a");
                        }),
                        "b"
                )
        );
        for (int type : List.of(7, 11, 12)) {
            assertThrows(
                    IOException.class,
                    () -> read(
                            raw(output -> {
                                output.writeByte(type);
                                output.writeUTF("a");
                                output.writeInt(-1);
                            }),
                            "b"
                    )
            );
        }
        assertThrows(
                IOException.class,
                () -> read(
                        raw(output -> {
                            output.writeByte(9);
                            output.writeUTF("a");
                            output.writeByte(0);
                            output.writeInt(Integer.MAX_VALUE);
                        }),
                        "b"
                )
        );
    }

    @Test
    void refusesDeepNesting() throws Exception {
        for (int type : List.of(9, 10)) {
            byte[] file = raw(output -> {
                output.writeByte(type);
                output.writeUTF("a");
                for (int i = 0; i < 100_000; i++) {
                    output.writeByte(type);
                    if (type == 9) {
                        output.writeInt(1);
                    } else {
                        output.writeUTF("a");
                    }
                }
            });
            assertThrows(IOException.class, () -> read(file, "b"), "type " + type);
        }
    }

    @Test
    void readsNestingUpToTheLimit() throws Exception {
        for (int type : List.of(9, 10)) {
            // The compound around everything is the first level.
            assertEquals(Map.of("b", 1L), read(nested(type, NbtReader.MAX_DEPTH - 1), "b"), "type " + type);
            byte[] tooDeep = nested(type, NbtReader.MAX_DEPTH);
            assertThrows(IOException.class, () -> read(tooDeep, "b"), "type " + type);
        }
    }

    /**
     * Creates a complete file with lists or compounds in each other, and the number {@code b} after them.
     */
    private static byte[] nested(int type, int levels) throws IOException {
        return raw(output -> {
            output.writeByte(type);
            output.writeUTF("a");
            for (int i = 1; i < levels; i++) {
                output.writeByte(type);
                if (type == 9) {
                    output.writeInt(1);
                } else {
                    output.writeUTF("a");
                }
            }
            // The end of every compound, or an empty list.
            output.write(new byte[type == 9 ? 5 : levels]);
            output.writeByte(3);
            output.writeUTF("b");
            output.writeInt(1);
            output.writeByte(0);
        });
    }

    /**
     * A small compressed file can contain gigabytes.
     */
    @Test
    void refusesHugeContent() throws Exception {
        byte[] file = raw(output -> {
            output.writeByte(7);
            output.writeUTF("a");
            output.writeInt(Integer.MAX_VALUE);
            byte[] zeros = new byte[1024 * 1024];
            for (long size = 0; size <= NbtReader.MAX_SIZE; size += zeros.length) {
                output.write(zeros);
            }
        });
        IOException error = assertThrows(IOException.class, () -> read(file, "b"));
        assertEquals("The file is too large", error.getMessage());
    }

    /**
     * Skipping the items one by one takes many seconds.
     */
    @Test
    void skipsLongListsQuickly() throws Exception {
        int length = 60 * 1024 * 1024;
        byte[] file = raw(output -> {
            output.writeByte(9);
            output.writeUTF("a");
            output.writeByte(1);
            output.writeInt(length);
            output.write(new byte[length]);
            output.writeByte(8);
            output.writeUTF("b");
            output.writeUTF("after");
            output.writeByte(0);
        });
        assertEquals(
                Map.of("b", "after"),
                assertTimeoutPreemptively(Duration.ofSeconds(5), () -> read(file, "a", "b"))
        );
    }

    @Test
    void skipsListsOfEverySize() throws Exception {
        int[] sizes = {0, 1, 2, 4, 8, 4, 8};
        for (int type = 1; type < sizes.length; type++) {
            int item = type;
            byte[] file = raw(output -> {
                output.writeByte(9);
                output.writeUTF("a");
                output.writeByte(item);
                output.writeInt(3);
                output.write(new byte[3 * sizes[item]]);
                output.writeByte(8);
                output.writeUTF("b");
                output.writeUTF("after");
                output.writeByte(0);
            });
            assertEquals(Map.of("b", "after"), read(file, "b"), "type " + type);
        }
    }

    @Test
    void stopsReadingAtTheLimit() throws Exception {
        byte[] file = raw(output -> {
            output.writeByte(7);
            output.writeUTF("a");
            output.writeInt(Integer.MAX_VALUE);
            byte[] zeros = new byte[1024 * 1024];
            for (long size = 0; size <= 4 * NbtReader.MAX_SIZE; size += zeros.length) {
                output.write(zeros);
            }
        });
        ByteArrayInputStream input = new ByteArrayInputStream(file);
        assertThrows(IOException.class, () -> NbtReader.read(input, Set.of("b")));
        assertTrue(input.available() > file.length / 2, input.available() + " of " + file.length + " bytes are left");
    }
}
