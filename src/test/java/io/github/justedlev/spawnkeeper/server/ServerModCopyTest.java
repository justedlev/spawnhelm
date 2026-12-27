package io.github.justedlev.spawnkeeper.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.UserException;
import io.github.justedlev.spawnkeeper.files.AppStorage;
import io.github.justedlev.spawnkeeper.files.Eula;
import io.github.justedlev.spawnkeeper.mods.local.Loader;
import io.github.justedlev.spawnkeeper.mods.local.ModCopy;
import io.github.justedlev.spawnkeeper.mods.local.ModFile;
import io.github.justedlev.spawnkeeper.mods.local.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.justedlev.spawnkeeper.mods.local.TestMods.fabric;
import static io.github.justedlev.spawnkeeper.mods.local.TestMods.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerModCopyTest {

    @TempDir
    Path directory;
    private Path client;
    private Path serverMods;
    private Server server;

    @BeforeEach
    void setUp() throws Exception {
        client = directory.resolve("client/mods");
        Path folder = Files.createDirectories(directory.resolve("server"));
        serverMods = folder.resolve("mods");
        server = new ServerManager(AppStorage.inHome(directory.resolve("home")), Configuration.defaults().servers())
                .add(ProfileFactory.create("A", FakeServer.createJar(folder)));
    }

    @Test
    void reservesServerAndLogsResult() throws Exception {
        List<ModFile> mods = List.of(mod("a"), mod("b"));
        write(serverMods.resolve("a.jar"), "something else");
        Logger logger = (Logger) LoggerFactory.getLogger(ServerModCopy.class);
        ListAppender<ILoggingEvent> log = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                // Otherwise the event reads the server only when it is asked, after the scope has ended.
                event.prepareForDeferredProcessing();
                super.append(event);
            }
        };
        log.start();
        logger.addAppender(log);
        try {
            ModCopy.Result result = ServerModCopy.copy(server, reserved(mods));
            assertEquals(mods.subList(1, 2), result.copied());
            assertEquals(mods.subList(0, 1), result.skipped());
        } finally {
            logger.detachAppender(log);
        }
        assertTrue(Files.exists(serverMods.resolve("b.jar")));
        assertFalse(server.isBusy());
        assertEquals(1, log.list.size());
        assertEquals("mods installed from a client: 1, skipped: 1", log.list.getFirst().getFormattedMessage());
        assertEquals(Map.of("server", server.profile().logName()), log.list.getFirst().getMDCPropertyMap());
    }

    @Test
    void releasesServerAfterFailure() throws Exception {
        List<ModFile> mods = List.of(mod("a"), mod("b"));
        Files.delete(client.resolve("b.jar"));
        assertEquals(
                "error.mods.gone",
                assertThrows(UserException.class, () -> ServerModCopy.copy(server, mods)).key()
        );
        assertFalse(Files.exists(serverMods));
        assertFalse(server.isBusy());
    }

    @Test
    void refusesRunningOrReservedServer() throws Exception {
        List<ModFile> mods = List.of(mod("a"));
        server.whileStopped(() -> {
            assertTrue(server.isBusy());
            assertEquals(
                    "error.server.busy",
                    assertThrows(UserException.class, () -> ServerModCopy.copy(server, mods)).key()
            );
            assertEquals("error.server.busy", assertThrows(UserException.class, server::start).key());
            return null;
        });
        Eula.setAccepted(directory.resolve("server"), true);
        server.start();
        try {
            assertEquals(
                    "error.server.running",
                    assertThrows(UserException.class, () -> ServerModCopy.copy(server, mods)).key()
            );
        } finally {
            server.process().kill();
            while (server.process().state().isActive()) {
                Thread.sleep(20);
            }
        }
        assertFalse(Files.exists(serverMods));
        assertFalse(server.isBusy());
    }

    /**
     * Returns the same mods, but fails if they are read while the server could start.
     */
    private List<ModFile> reserved(List<ModFile> mods) {
        return new AbstractList<>() {
            @Override
            public ModFile get(int index) {
                assertTrue(server.isBusy());
                return mods.get(index);
            }

            @Override
            public int size() {
                return mods.size();
            }
        };
    }

    private ModFile mod(String id) throws IOException {
        Path file = fabric(client, id, "\"environment\": \"*\"");
        return new ModFile(file, id, "1.0", Set.of(Loader.FABRIC), Side.BOTH, Set.of(id), Set.of(id), Set.of());
    }
}
