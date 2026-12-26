package io.github.justedlev.spawnkeeper.worlds;

import io.github.justedlev.spawnkeeper.server.LaunchCommand;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds out whether a world is open, without locking anything itself. Even a short lock could make Minecraft refuse the
 * world if the user opens it at the same moment.
 *
 * <p>Minecraft locks {@code session.lock} since version 1.16. Nothing shows that an older version has a world open.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WorldLock {

    private static final String FILE = "session.lock";
    private static final Path LINUX_LOCKS = Path.of("/proc/locks");
    /**
     * For example {@code 3: POSIX  ADVISORY  WRITE 395614 08:30:108649 0 EOF}.
     */
    private static final Pattern LINUX_LOCK = Pattern.compile("\\sWRITE\\s+-?\\d+\\s+[0-9a-f]+:[0-9a-f]+:(\\d+)\\s");

    public static boolean isOpen(Path world) throws IOException {
        Path file = world.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        return LaunchCommand.isWindows() ? isReadingRefused(file) : isListed(file);
    }

    /**
     * Windows does not let other programs read what is locked.
     */
    private static boolean isReadingRefused(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            try {
                input.read();
                return false;
            } catch (IOException e) {
                return true;
            }
        }
    }

    /**
     * Linux lists all locks. The number of the disk is not compared, because it can differ from the one of the file,
     * for example with Btrfs. In the worst case, a world is refused although it is not open.
     */
    private static boolean isListed(Path file) throws IOException {
        String number = Files.getAttribute(file, "unix:ino").toString();
        try (Stream<String> locks = Files.lines(LINUX_LOCKS)) {
            return locks.map(LINUX_LOCK::matcher)
                    .filter(Matcher::find)
                    .anyMatch(lock -> lock.group(1).equals(number));
        }
    }
}
