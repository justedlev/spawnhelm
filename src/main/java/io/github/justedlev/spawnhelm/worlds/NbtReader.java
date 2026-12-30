package io.github.justedlev.spawnhelm.worlds;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Reads single values from a file in Minecraft's NBT format, and skips everything else. A damaged or malicious file
 * cannot use up the memory, because only the wanted values are kept, and the size and the nesting are limited.
 *
 * @see <a href="https://minecraft.wiki/w/NBT_format">The format</a>
 */
final class NbtReader {

    /**
     * Files of clients with many mods have a few megabytes. The game itself refuses files above 100 MB.
     */
    static final long MAX_SIZE = 64L * 1024 * 1024;
    /**
     * The same limit as in the game.
     */
    static final int MAX_DEPTH = 512;
    /**
     * Longer lists are cut off.
     */
    static final int MAX_LIST = 64;
    /**
     * The only arrays of interest are identifiers of players.
     */
    private static final int KEPT_INTS = 4;

    private static final int END = 0;
    private static final int BYTE = 1;
    private static final int SHORT = 2;
    private static final int INT = 3;
    private static final int LONG = 4;
    private static final int FLOAT = 5;
    private static final int DOUBLE = 6;
    private static final int BYTE_ARRAY = 7;
    private static final int STRING = 8;
    private static final int LIST = 9;
    private static final int COMPOUND = 10;
    private static final int INT_ARRAY = 11;
    private static final int LONG_ARRAY = 12;

    private final DataInputStream input;
    private final Set<String> wanted;
    /**
     * The compounds that contain wanted values. The others are skipped without building any paths.
     */
    private final Set<String> parents = new HashSet<>();
    private final Map<String, Object> values = new HashMap<>();

    private NbtReader(InputStream input, Set<String> wanted) {
        this.input = new DataInputStream(input);
        this.wanted = wanted;
        for (String path : wanted) {
            for (int dot = path.indexOf('.'); dot >= 0; dot = path.indexOf('.', dot + 1)) {
                parents.add(path.substring(0, dot));
            }
        }
    }

    /**
     * Returns the wanted values that the file has.
     *
     * @param compressed the content of the file. All files of worlds are compressed with gzip.
     * @param wanted     the names of the values with those of the compounds around them, such as {@code Data.LevelName}
     * @return by the same names: a {@link Long} for every whole number, a {@link String}, a list of strings, an array
     * of 4 {@code int} values, or {@code true} for a compound. Values of other types are missing.
     * @throws IOException also if the file is damaged or exceeds a limit
     */
    static Map<String, Object> read(InputStream compressed, Set<String> wanted) throws IOException {
        NbtReader reader = new NbtReader(
                new BufferedInputStream(new LimitedStream(new GZIPInputStream(compressed), MAX_SIZE)),
                wanted
        );
        if (reader.input.readUnsignedByte() != COMPOUND) {
            throw new IOException("The file does not begin with a compound");
        }
        reader.input.readUTF();
        reader.readCompound("", 1);
        return reader.values;
    }

    /**
     * @param path the name of the compound, empty for the one around everything, or null if nothing in it is wanted
     */
    private void readCompound(String path, int depth) throws IOException {
        checkDepth(depth);
        int type;
        while ((type = input.readUnsignedByte()) != END) {
            String name = input.readUTF();
            if (path == null) {
                skip(type, depth);
            } else {
                readValue(type, path.isEmpty() ? name : path + "." + name, depth);
            }
        }
    }

    private void readValue(int type, String path, int depth) throws IOException {
        if (type == COMPOUND) {
            if (wanted.contains(path)) {
                values.put(path, true);
            }
            readCompound(parents.contains(path) ? path : null, depth + 1);
        } else if (wanted.contains(path)) {
            switch (type) {
                case BYTE -> values.put(path, (long) input.readByte());
                case SHORT -> values.put(path, (long) input.readShort());
                case INT -> values.put(path, (long) input.readInt());
                case LONG -> values.put(path, input.readLong());
                case STRING -> values.put(path, input.readUTF());
                case LIST -> readList(path, depth);
                case INT_ARRAY -> readInts(path);
                default -> skip(type, depth);
            }
        } else {
            skip(type, depth);
        }
    }

    private void readList(String path, int depth) throws IOException {
        int type = input.readUnsignedByte();
        int length = readLength();
        if (type != STRING) {
            skipItems(type, length, depth);
            return;
        }
        List<String> items = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            String item = input.readUTF();
            if (i < MAX_LIST) {
                items.add(item);
            }
        }
        values.put(path, List.copyOf(items));
    }

    private void readInts(String path) throws IOException {
        int length = readLength();
        if (length != KEPT_INTS) {
            input.skipNBytes((long) length * Integer.BYTES);
            return;
        }
        int[] ints = new int[KEPT_INTS];
        for (int i = 0; i < length; i++) {
            ints[i] = input.readInt();
        }
        values.put(path, ints);
    }

    private void skip(int type, int depth) throws IOException {
        switch (type) {
            case BYTE, SHORT, INT, LONG, FLOAT, DOUBLE -> input.skipNBytes(numberSize(type));
            case BYTE_ARRAY -> input.skipNBytes(readLength());
            case INT_ARRAY -> input.skipNBytes((long) readLength() * Integer.BYTES);
            case LONG_ARRAY -> input.skipNBytes((long) readLength() * Long.BYTES);
            case STRING -> input.skipNBytes(input.readUnsignedShort());
            case LIST -> skipItems(input.readUnsignedByte(), readLength(), depth);
            case COMPOUND -> readCompound(null, depth + 1);
            default -> throw new IOException("Unknown type: " + type);
        }
    }

    private void skipItems(int type, int length, int depth) throws IOException {
        checkDepth(depth + 1);
        if (type == END && length > 0) {
            // Such items have no size, so nothing would limit their number.
            throw new IOException("A list has items without a type");
        }
        int size = numberSize(type);
        if (size > 0) {
            // Skipping millions of numbers one by one takes many seconds.
            input.skipNBytes((long) length * size);
            return;
        }
        for (int i = 0; i < length; i++) {
            skip(type, depth + 1);
        }
    }

    /**
     * Returns how many bytes a number has, or 0 if the type is not a number.
     */
    private static int numberSize(int type) {
        return switch (type) {
            case BYTE -> Byte.BYTES;
            case SHORT -> Short.BYTES;
            case INT, FLOAT -> Integer.BYTES;
            case LONG, DOUBLE -> Long.BYTES;
            default -> 0;
        };
    }

    private int readLength() throws IOException {
        int length = input.readInt();
        if (length < 0) {
            throw new IOException("Negative length: " + length);
        }
        return length;
    }

    private static void checkDepth(int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("The values are nested too deeply");
        }
    }

    /**
     * Fails after a number of bytes, because a small compressed file can contain an enormous one.
     */
    private static final class LimitedStream extends FilterInputStream {

        private long left;

        private LimitedStream(InputStream input, long limit) {
            super(input);
            left = limit;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            count(value < 0 ? 0 : 1);
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, length);
            count(Math.max(0, count));
            return count;
        }

        @Override
        public long skip(long length) throws IOException {
            // Without this, up to 2 GB would be unpacked before they are counted.
            long count = super.skip(Math.min(length, left + 1));
            count(count);
            return count;
        }

        private void count(long bytes) throws IOException {
            left -= bytes;
            if (left < 0) {
                throw new EOFException("The file is too large");
            }
        }
    }
}
