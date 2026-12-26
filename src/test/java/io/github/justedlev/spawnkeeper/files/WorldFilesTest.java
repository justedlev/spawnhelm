package io.github.justedlev.spawnkeeper.files;

import io.github.justedlev.spawnkeeper.UserException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class WorldFilesTest {

    private static final TransferProgress NO_PROGRESS = share -> {
    };

    @TempDir
    Path temporary;

    private Path world;
    private Path server;

    @BeforeEach
    void createWorld() throws IOException {
        world = temporary.resolve("world");
        server = temporary.resolve("server");
        write(world.resolve("level.dat"), "level");
        write(world.resolve("region/r.mca"), "blocks");
        write(world.resolve("session.lock"), "lock");
        Files.createDirectories(world.resolve("datapacks"));
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static void link(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (FileSystemException e) {
            // Windows only allows this for administrators and in developer mode.
            if (File.separatorChar == '\\') {
                throw new TestAbortedException("Links cannot be created here", e);
            }
            throw e;
        }
    }

    private WorldFiles read() throws IOException, UserException {
        return WorldFiles.of(world, server, NO_PROGRESS);
    }

    private void assertRefused(String key) {
        assertEquals(key, assertThrows(UserException.class, this::read).key());
    }

    @Test
    void copiesEverythingButTheLock() throws Exception {
        List<Double> shares = new ArrayList<>();
        WorldFiles files = read();
        assertEquals(15, files.size());
        Files.createDirectory(server);
        files.copyTo(server.resolve("world"), shares::add);
        assertEquals("level", Files.readString(server.resolve("world/level.dat")));
        assertEquals("blocks", Files.readString(server.resolve("world/region/r.mca")));
        assertTrue(Files.isDirectory(server.resolve("world/datapacks")));
        assertFalse(Files.exists(server.resolve("world/session.lock")));
        assertEquals(shares.stream().sorted().toList(), shares);
        assertEquals(files, read());
    }

    @Test
    void noticesChanges() throws Exception {
        WorldFiles before = read();
        // Only opening the world already changes this file.
        Files.setLastModifiedTime(world.resolve("session.lock"), FileTime.from(Instant.EPOCH));
        WorldFiles opened = read();
        assertNotEquals(before, opened);
        write(world.resolve("region/new.mca"), "");
        assertNotEquals(opened, read());
    }

    @Test
    void copiesWhatLinksLeadTo() throws Exception {
        write(temporary.resolve("disk/DIM1/r.mca"), "end");
        link(world.resolve("DIM1"), temporary.resolve("disk/DIM1"));
        Files.createDirectory(server);
        read().copyTo(server.resolve("world"), NO_PROGRESS);
        assertTrue(Files.isDirectory(server.resolve("world/DIM1"), LinkOption.NOFOLLOW_LINKS));
        assertEquals("end", Files.readString(server.resolve("world/DIM1/r.mca")));
        assertTrue(Files.isSymbolicLink(world.resolve("DIM1")));
    }

    @Test
    void refusesLinksThatCannotBeFollowed() throws Exception {
        Path link = world.resolve("link");
        link(link, temporary.resolve("missing"));
        assertRefused("error.world.link-broken");
        Files.delete(link);
        link(link, world);
        assertRefused("error.world.link-loop");
        Files.delete(link);
        Files.createDirectory(server);
        link(link, server);
        assertRefused("error.world.link-loop");
    }

    @Test
    void stopsWhenCanceled() throws Exception {
        TransferProgress canceled = share -> {
            throw new InterruptedIOException();
        };
        assertThrows(InterruptedIOException.class, () -> WorldFiles.of(world, server, canceled));
        WorldFiles files = read();
        Files.createDirectory(server);
        assertThrows(InterruptedIOException.class, () -> files.copyTo(server.resolve("world"), canceled));
    }

    @Test
    void refusesMissingWorld() {
        world = temporary.resolve("missing");
        assertRefused("error.world.gone");
    }
}
