package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.AppStorage;
import io.github.justedlev.spawnhelm.files.DataFolder;
import io.github.justedlev.spawnhelm.files.Eula;
import io.github.justedlev.spawnhelm.model.BackupSchedule;
import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.abort;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Two servers in one folder would damage the same world, however the folder is written.
 */
class ServerFolderTest {

    @TempDir
    private Path temporary;
    private AppStorage storage;
    private ServerManager manager;

    @BeforeEach
    void createManager() throws IOException {
        storage = AppStorage.inHome(temporary.resolve("home"));
        load();
    }

    @Test
    void checksAgainAfterALinkChanges() throws Exception {
        Path first = Files.createDirectory(temporary.resolve("first"));
        Path second = Files.createDirectory(temporary.resolve("second"));
        Path alias = temporary.resolve("alias");
        link(alias, second);
        Server original = manager.add(profile("First", first));
        Server redirected = manager.add(profile("Second", alias));
        manager.findSharedFolders();

        Files.delete(alias);
        link(alias, first);
        assertKey("error.server.shared", () -> redirected.whileStopped(() -> true));
        assertKey("error.server.shared", original::start);
        assertKey("error.server.shared", () -> WorldBackup.create(redirected));

        Files.delete(alias);
        link(alias, second);
        assertTrue(redirected.whileStopped(() -> true));
    }

    @Test
    void refusesOtherPathsOfTheSameFolder() throws Exception {
        Path folder = Files.createDirectory(temporary.resolve("a"));
        Files.createDirectory(temporary.resolve("b"));
        Server first = manager.add(profile("First", folder));
        Path relative = Path.of("").toAbsolutePath().getRoot().equals(folder.getRoot())
                ? Path.of("").toAbsolutePath().relativize(folder) : folder;
        for (Path same : List.of(folder, temporary.resolve("b/../a"), temporary.resolve("./a"), relative)) {
            UserException error = assertThrows(UserException.class, () -> manager.add(profile("Copy", same)));
            assertEquals("error.server.duplicate", error.key());
            assertArrayEquals(new Object[]{"First"}, error.arguments());
        }
        assertEquals(List.of(first), manager.servers());
        assertEquals(List.of(first.profile()), storage.loadServers());
        manager.add(profile("Second", temporary.resolve("b")));
        manager.add(profile("Inner", Files.createDirectory(folder.resolve("inner"))));
        assertEquals(3, storage.loadServers().size());
    }

    @Test
    void refusesLinkToTheSameFolder() throws Exception {
        Path folder = Files.createDirectories(temporary.resolve("real/a"));
        link(temporary.resolve("alias"), temporary.resolve("real"));
        link(temporary.resolve("direct"), folder);
        manager.add(profile("First", folder));
        assertKey("error.server.duplicate", () -> manager.add(profile("Copy", temporary.resolve("alias/a"))));
        assertKey("error.server.duplicate", () -> manager.add(profile("Copy", temporary.resolve("direct"))));
    }

    /**
     * After a link, {@code ..} leads to the parent of its target, so removing both from the path would be wrong.
     */
    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "Windows removes .. from a path before it follows links")
    void distinguishesFoldersBehindLinks() throws Exception {
        Files.createDirectories(temporary.resolve("other/inner"));
        Path hidden = Files.createDirectory(temporary.resolve("other/a"));
        link(temporary.resolve("link"), temporary.resolve("other/inner"));
        manager.add(profile("First", Files.createDirectory(temporary.resolve("a"))));
        manager.add(profile("Second", temporary.resolve("link/../a")));
        assertKey("error.server.duplicate", () -> manager.add(profile("Third", hidden)));
    }

    @Test
    void ignoresCaseIfTheFileSystemDoes() throws Exception {
        Path folder = Files.createDirectory(temporary.resolve("server"));
        Path upper = temporary.resolve("server".toUpperCase(Locale.ROOT));
        assumeTrue(Files.exists(upper), "This file system distinguishes upper and lower case");
        manager.add(profile("First", folder));
        assertKey("error.server.duplicate", () -> manager.add(profile("Copy", upper)));
    }

    @Test
    void comparesPathsOfMissingFolders() throws Exception {
        manager.add(profile("First", temporary.resolve("missing")));
        assertKey("error.server.duplicate", () -> manager.add(profile("Copy", temporary.resolve("b/../missing"))));
        manager.add(profile("Second", temporary.resolve("missing too")));
        load();
        assertEquals(List.of(), manager.findSharedFolders());
        assertEquals(2, manager.servers().size());
    }

    @Test
    void addsFolderOnlyOnceAtTheSameTime() throws Exception {
        try (var threads = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 50; i++) {
                Path folder = Files.createDirectory(temporary.resolve("server" + i));
                CyclicBarrier barrier = new CyclicBarrier(2);
                List<Future<Boolean>> results = threads.invokeAll(
                        Stream.of(folder, folder.resolve("../server" + i))
                                .<Callable<Boolean>>map(path -> () -> {
                                    barrier.await();
                                    return isAdded(path);
                                })
                                .toList()
                );
                assertTrue(results.get(0).get() ^ results.get(1).get());
                assertEquals(i + 1, manager.servers().size());
            }
        }
        assertEquals(50, storage.loadServers().size());
    }

    private boolean isAdded(Path folder) throws IOException {
        try {
            manager.add(profile("Server", folder));
            return true;
        } catch (UserException e) {
            assertEquals("error.server.duplicate", e.key());
            return false;
        }
    }

    @Test
    void refusesChangeToFolderOfAnotherServer() throws Exception {
        Path folder = Files.createDirectory(temporary.resolve("a"));
        Path free = Files.createDirectory(temporary.resolve("c"));
        manager.add(profile("First", folder));
        Server second = manager.add(profile("Second", Files.createDirectory(temporary.resolve("b"))));
        ServerProfile previous = second.profile();
        assertKey(
                "error.server.duplicate",
                () -> manager.update(second, previous.withDirectory(temporary.resolve("b/../a").toString()))
        );
        assertEquals(previous, second.profile());
        assertEquals(previous, storage.loadServers().get(1));

        // Another path of its own folder is not a conflict.
        manager.update(second, previous.withDirectory(temporary.resolve("a/../b").toString()));
        manager.update(second, previous.withDirectory(free.toString()));
        assertEquals(free, storage.loadServers().get(1).directoryPath());
    }

    @Test
    void failedSaveChangesNothing() throws Exception {
        Path folder = Files.createDirectory(temporary.resolve("a"));
        Server first = manager.add(profile("First", folder));
        ServerProfile previous = first.profile();
        Path data = DataFolder.of(temporary.resolve("home"));
        Path moved = Files.move(data, temporary.resolve("moved"));
        Files.createFile(data);
        Path free = Files.createDirectory(temporary.resolve("b"));
        assertThrows(IOException.class, () -> manager.add(profile("Second", free)));
        assertThrows(IOException.class, () -> manager.update(first, previous.withDirectory(free.toString())));
        assertEquals(List.of(first), manager.servers());
        assertEquals(previous, first.profile());

        Files.delete(data);
        Files.move(moved, data);
        // The folder of the failed attempt is free again.
        manager.add(profile("Second", free));
        assertEquals(2, storage.loadServers().size());
    }

    @Test
    void savedConflictStaysUntilTheUserResolvesIt() throws Exception {
        Path folder = Files.createDirectory(temporary.resolve("a"));
        ServerProfile first = runnable("First", folder);
        ServerProfile copy = copy("Copy", first, temporary.resolve("b/../a"));
        ServerProfile other = runnable("Other", Files.createDirectory(temporary.resolve("b")));
        List<ServerProfile> saved = List.of(first, copy, other);
        storage.saveServers(saved);
        load();
        List<Server> servers = manager.servers();
        assertEquals(saved, servers.stream().map(Server::profile).toList());
        assertEquals(List.of(servers.subList(0, 2)), manager.findSharedFolders());
        assertEquals(saved, storage.loadServers());

        for (Server server : servers.subList(0, 2)) {
            assertKey("error.server.shared", server::start);
            assertKey("error.server.shared", () -> WorldBackup.create(server));
            assertKey(
                    "error.server.shared", () -> WorldBackup.restore(
                            server, folder.resolve("backups/a.zip"), server.profile()::directoryPath)
            );
            assertKey("error.server.shared", () -> server.whileStopped(() -> null));
            assertFalse(server.isBusy());
        }
        servers.get(2).whileStopped(() -> null);
        // Other changes are possible and keep both.
        manager.update(servers.get(2), other.withJavaPath(""));
        manager.updateBackups(servers.get(2), BackupSchedule.OFF);
        assertEquals(saved, storage.loadServers());

        manager.remove(servers.get(1));
        assertTrue(Files.exists(first.jarPath()));
        assertEquals(List.of(first, other), storage.loadServers());
        assertEquals(List.of(), manager.findSharedFolders());
        run(servers.get(0));
    }

    /**
     * The window can be used before the comparison in the background has finished.
     */
    @Test
    void savedConflictIsRefusedBeforeItWasSearched() throws Exception {
        ServerProfile first = runnable("First", Files.createDirectory(temporary.resolve("a")));
        storage.saveServers(List.of(first, copy("Copy", first, temporary.resolve("b/../a"))));
        Files.createDirectory(temporary.resolve("b"));
        load();
        for (Server server : manager.servers()) {
            assertKey("error.server.shared", server::start);
        }
    }

    /**
     * Like a drive that is connected while the application runs.
     */
    @Test
    void comparesAgainWhenFolderAppears() throws Exception {
        Path folder = Files.createDirectory(temporary.resolve("a"));
        ServerProfile first = runnable("First", folder);
        Path alias = temporary.resolve("alias");
        storage.saveServers(List.of(first, copy("Copy", first, alias)));
        load();
        assertEquals(List.of(), manager.findSharedFolders());
        Server server = manager.servers().get(0);
        server.whileStopped(() -> null);
        link(alias, folder);
        assertKey("error.server.shared", manager.servers().get(1)::start);
        assertKey("error.server.shared", server::start);
    }

    @Test
    void damagedPathDoesNotAffectOtherServers() throws Exception {
        ServerProfile first = profile("First", Files.createDirectory(temporary.resolve("a")));
        storage.saveServers(List.of(first.withDirectory("a\0b"), first));
        load();
        assertEquals(List.of(), manager.findSharedFolders());
        manager.servers().get(1).whileStopped(() -> null);
        manager.add(profile("Second", Files.createDirectory(temporary.resolve("b"))));
        assertEquals(3, storage.loadServers().size());
    }

    private void load() throws IOException {
        manager = new ServerManager(storage, Configuration.defaults().servers());
    }

    private static void run(Server server) throws Exception {
        server.start();
        server.process().kill();
        while (server.process().state().isActive()) {
            Thread.sleep(20);
        }
    }

    /**
     * Unlike {@link ServerProfile#create}, keeps the path as it is.
     */
    private static ServerProfile profile(String name, Path folder) {
        return ServerProfile.create(name, folder.resolve("server.jar")).withDirectory(folder.toString());
    }

    private static ServerProfile runnable(String name, Path folder) throws IOException {
        Eula.setAccepted(folder, true);
        return ServerProfile.create(name, FakeServer.createJar(folder));
    }

    private static ServerProfile copy(String name, ServerProfile original, Path folder) {
        return ServerProfile.create(name, original.jarPath()).withDirectory(folder.toString());
    }

    private static void link(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (FileSystemException e) {
            if (!System.getProperty("os.name").startsWith("Windows") || e instanceof FileAlreadyExistsException) {
                throw e;
            }
            abort("Windows only lets some users create links: " + e);
        }
    }

    private static void assertKey(String key, Executable action) {
        assertEquals(key, assertThrows(UserException.class, action).key());
    }
}
