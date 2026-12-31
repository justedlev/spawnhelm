package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import lombok.RequiredArgsConstructor;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts the archive of a portable version. Nothing is ever written outside of the target, no links are created, and
 * existing files are not replaced.
 *
 * <p>Java cannot read tar files. This class only knows what {@code packaging/build-installer.sh} puts into them, and
 * refuses everything else.
 */
@RequiredArgsConstructor
final class PortableArchive {

    /**
     * The folder that contains everything in the archive.
     */
    private static final String PREFIX = "Spawnhelm/";
    private static final long MAX_SIZE = 2L * 1024 * 1024 * 1024;
    private static final int MAX_NAME = 4096;
    private static final int BLOCK = 512;

    private final Path target;
    /**
     * The folders that are extracted, relative to the one in the archive.
     */
    private final List<Path> folders;
    private final byte[] buffer = new byte[64 * 1024];
    private long written;

    void extract(Path archive, boolean zip, TransferProgress progress) throws IOException, UserException {
        long size = Files.size(archive);
        try (InputStream file = new Counting(Files.newInputStream(archive), size, progress)) {
            if (zip) {
                extractZip(new ZipInputStream(file, StandardCharsets.UTF_8));
            } else {
                extractTar(new BufferedInputStream(new GZIPInputStream(file), buffer.length));
            }
        }
    }

    private void extractZip(ZipInputStream zip) throws IOException, UserException {
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null) {
            Path path = resolve(entry.getName());
            if (!entry.isDirectory() && isWanted(path)) {
                write(zip, Long.MAX_VALUE, path);
            }
        }
    }

    private void extractTar(InputStream tar) throws IOException, UserException {
        String longName = null;
        byte[] header;
        while ((header = tar.readNBytes(BLOCK)).length > 0) {
            if (header.length < BLOCK) {
                throw new EOFException("The archive ends too early");
            }
            if (header[0] == 0) {
                // Two empty blocks mark the end.
                return;
            }
            char type = (char) header[156];
            long size = number(header, 124, 12);
            // The field for the beginning of long names is only used by formats that this class does not read.
            String name = longName == null ? text(header, 0, 100) : longName;
            longName = null;
            switch (type) {
                case 'L' -> {
                    if (size > MAX_NAME) {
                        throw unsafe();
                    }
                    byte[] content = tar.readNBytes((int) size);
                    longName = text(content, 0, content.length);
                }
                case '0', '\0' -> {
                    Path path = resolve(name);
                    if (isWanted(path)) {
                        write(tar, size, path);
                        if ((number(header, 100, 8) & 0111) != 0 && !path.toFile().setExecutable(true, false)) {
                            throw new IOException("A program could not be made executable");
                        }
                    } else {
                        tar.skipNBytes(size);
                    }
                }
                // tar writes files with the same content only once if they were linked, such as the licenses of Java.
                case '1' -> {
                    Path path = resolve(name);
                    Path source = resolve(text(header, 157, 100));
                    if (isWanted(path)) {
                        Files.createDirectories(path.getParent());
                        Files.copy(source, path);
                    }
                }
                case '5' -> resolve(name);
                default -> throw unsafe();
            }
            tar.skipNBytes((BLOCK - size % BLOCK) % BLOCK);
        }
        throw new EOFException("The archive ends too early");
    }

    private static String text(byte[] block, int offset, int length) {
        int end = offset;
        while (end < offset + length && block[end] != 0) {
            end++;
        }
        return new String(block, offset, end - offset, StandardCharsets.UTF_8);
    }

    /**
     * Numbers are octal text. Files that are too large for that are refused.
     */
    private static long number(byte[] header, int offset, int length) throws UserException {
        String text = text(header, offset, length).strip();
        if (!text.matches("[0-7]{0,11}")) {
            throw unsafe();
        }
        return text.isEmpty() ? 0 : Long.parseLong(text, 8);
    }

    private Path resolve(String name) throws UserException {
        String path = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        if ((path + "/").equals(PREFIX)) {
            return target;
        }
        // Windows gives a special meaning to a colon, and treats a backslash as a separator.
        boolean safe = path.startsWith(PREFIX) && path.chars().noneMatch(c -> c < ' ' || c == '\\' || c == ':')
                && Stream.of(path.split("/", -1)).noneMatch(part -> part.isBlank() || part.equals(".")
                || part.equals(".."));
        if (!safe) {
            throw unsafe();
        }
        // Checked once more in the usual way, in case the system understands a name differently.
        Path resolved = target.resolve(path.substring(PREFIX.length())).normalize();
        if (!resolved.startsWith(target.normalize())) {
            throw unsafe();
        }
        return resolved;
    }

    private boolean isWanted(Path path) {
        return folders.stream().anyMatch(folder -> path.startsWith(target.resolve(folder)));
    }

    private void write(InputStream input, long size, Path path) throws IOException, UserException {
        Files.createDirectories(path.getParent());
        try (FileChannel output = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            long left = size;
            int count;
            while (left > 0 && (count = input.read(buffer, 0, (int) Math.min(buffer.length, left))) > 0) {
                written += count;
                if (written > MAX_SIZE) {
                    throw unsafe();
                }
                ByteBuffer content = ByteBuffer.wrap(buffer, 0, count);
                while (content.hasRemaining()) {
                    output.write(content);
                }
                left -= count;
            }
            if (left > 0 && size != Long.MAX_VALUE) {
                throw new EOFException("The archive ends too early");
            }
            // The launcher must not begin to use files that a power failure could still lose.
            output.force(true);
        }
    }

    private static UserException unsafe() {
        return new UserException("error.update.format");
    }

    /**
     * Reports how much of the archive was read. This also stops the extraction if the user cancels it.
     */
    private static final class Counting extends FilterInputStream {

        private final long size;
        private final TransferProgress progress;
        private long count;

        private Counting(InputStream input, long size, TransferProgress progress) {
            super(input);
            this.size = size;
            this.progress = progress;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            report(value < 0 ? 0 : 1);
            return value;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            int read = super.read(target, offset, length);
            report(Math.max(0, read));
            return read;
        }

        private void report(int read) throws IOException {
            count += read;
            progress.accept(Math.min(1.0, (double) count / size));
        }
    }
}
