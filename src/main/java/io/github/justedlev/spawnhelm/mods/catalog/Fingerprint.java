package io.github.justedlev.spawnhelm.mods.catalog;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The number by which CurseForge finds a file: MurmurHash2 with the seed 1, without the bytes of whitespace. Different
 * files can have the same one, so it proves nothing.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Fingerprint {

    private static final int FACTOR = 0x5bd1e995;

    /**
     * Receives the bytes that count.
     */
    private interface Receiver {
        void accept(byte value);
    }

    /**
     * Mixes four bytes at a time.
     */
    private static final class Hash implements Receiver {

        private int value;
        private int block;
        private int count;

        private Hash(long length) {
            value = 1 ^ (int) length;
        }

        @Override
        public void accept(byte next) {
            block |= (next & 0xFF) << 8 * count;
            count++;
            if (count == 4) {
                block *= FACTOR;
                block ^= block >>> 24;
                block *= FACTOR;
                value *= FACTOR;
                value ^= block;
                block = 0;
                count = 0;
            }
        }

        private long finish() {
            if (count > 0) {
                value ^= block;
                value *= FACTOR;
            }
            value ^= value >>> 13;
            value *= FACTOR;
            value ^= value >>> 15;
            return Integer.toUnsignedLong(value);
        }
    }

    static long of(Path file) throws IOException {
        long[] length = new long[1];
        // The hash begins with the length, so the file is read twice instead of keeping it in memory.
        read(file, value -> length[0]++);
        Hash hash = new Hash(length[0]);
        read(file, hash);
        return hash.finish();
    }

    private static void read(Path file, Receiver receiver) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                for (int i = 0; i < count; i++) {
                    if (!isWhitespace(buffer[i])) {
                        receiver.accept(buffer[i]);
                    }
                }
            }
        }
    }

    private static boolean isWhitespace(byte value) {
        return value == '\t' || value == '\n' || value == '\r' || value == ' ';
    }
}
