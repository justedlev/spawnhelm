package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.files.PropertiesFile;
import io.github.justedlev.spawnkeeper.files.ServerLayout;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Keeps servers that run at the same time on different ports.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServerPorts {

    /**
     * The running server that already uses a port.
     */
    public record Conflict(Server server, int port) {
    }

    /**
     * Finds a running server that uses the port with which the given server would start now.
     */
    public static Optional<Conflict> findConflict(Server server, List<Server> all) {
        ServerAddress address = ServerAddress.of(server.profile().directoryPath());
        return all.stream()
                .filter(other -> other != server)
                .filter(other -> other.process().address().filter(address::conflictsWith).isPresent())
                .findFirst()
                .map(other -> new Conflict(other, address.port()));
    }

    /**
     * Gives a new server the first port, from the default one up, that no other server uses.
     */
    public static void assignFree(Server server, List<Server> all) throws IOException {
        int port = firstFree(usedPorts(server, all));
        update(server.profile().directoryPath(), Map.of("server-port", String.valueOf(port)));
    }

    /**
     * Changes the address of a server from another computer so that it can run on this one. Its port stays if no other
     * server uses it. An address that this computer does not have is removed, because the server could not start.
     *
     * @param directory the folder of the server, which is not in the list yet
     */
    static void adapt(Path directory, List<Server> all) throws IOException {
        ServerAddress address = ServerAddress.of(directory);
        Set<Integer> used = usedPorts(null, all);
        Map<String, String> changes = new HashMap<>();
        if (used.contains(address.port()) || address.port() < 0 || address.port() > ServerAddress.HIGHEST_PORT) {
            changes.put("server-port", String.valueOf(firstFree(used)));
        }
        if (!address.ip().isEmpty() && !isOwn(address.ip())) {
            changes.put("server-ip", "");
        }
        if (!changes.isEmpty()) {
            update(directory, changes);
        }
    }

    /**
     * Whether this computer has the address. Host names count as foreign, because looking them up could take long.
     */
    private static boolean isOwn(String ip) {
        return ServerAddress.parseIp(ip).filter(ServerPorts::isOwn).isPresent();
    }

    private static boolean isOwn(InetAddress address) {
        return address.isAnyLocalAddress() || Try.of(() -> NetworkInterface.getByInetAddress(address))
                .map(Objects::nonNull)
                .recover(SocketException.class, e -> false)
                .get();
    }

    /**
     * @param except the server whose own port does not count, or null
     */
    private static Set<Integer> usedPorts(Server except, List<Server> all) {
        Set<Integer> used = new HashSet<>();
        for (Server other : all) {
            if (other != except) {
                used.add(ServerAddress.of(other.profile().directoryPath()).port());
                other.process().address().ifPresent(address -> used.add(address.port()));
            }
        }
        return used;
    }

    private static int firstFree(Set<Integer> used) {
        int port = ServerAddress.DEFAULT_PORT;
        while (used.contains(port) && port < ServerAddress.HIGHEST_PORT) {
            port++;
        }
        return port;
    }

    private static void update(Path directory, Map<String, String> changes) throws IOException {
        PropertiesFile.update(ServerLayout.properties(directory), changes);
    }
}
