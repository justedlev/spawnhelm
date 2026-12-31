package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.model.ServerProfile;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;
import io.github.justedlev.spawnhelm.server.LogScope;
import io.github.justedlev.spawnhelm.server.Server;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Remembers the types of all servers in the list. They are read from files in the background, and only again if the
 * files can have changed. All methods belong to the interface thread.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class ServerTypes {

    /**
     * A drive that does not answer keeps the thread of each reading, and other work needs threads too.
     */
    static final int AT_ONCE = 4;

    /**
     * What decides which files are read.
     */
    private record Source(String directory, String jarName) {

        private static Source of(ServerProfile profile) {
            return new Source(profile.directory(), profile.jarName());
        }
    }

    /**
     * Identifies a reading, because one of a previous file can still report a result.
     */
    private static final class Reading {
    }

    /**
     * What is known about a server.
     */
    private static final class Entry {
        private Source source;
        /**
         * Null if it is not known.
         */
        private ServerType type;
        /**
         * Null while the current file is not read.
         */
        private Reading reading;
        private boolean outdated = true;
        private boolean busy;
        private boolean active;
    }

    private final Background background;
    /**
     * Reads the files on a background thread.
     */
    private final Function<ServerProfile, ServerSoftware> detector;
    private final Map<Server, Entry> entries = new HashMap<>();
    /**
     * How many readings have not ended, also those of previous files and removed servers.
     */
    private int running;

    /**
     * Returns what is known now, and never reads anything.
     */
    Optional<ServerType> get(Server server) {
        return Optional.ofNullable(entries.get(server)).map(entry -> entry.type);
    }

    /**
     * Reads the type again at the next opportunity, also if this has failed before. The last one stays until then.
     */
    void outdate(Server server) {
        Optional.ofNullable(entries.get(server)).ifPresent(entry -> entry.outdated = true);
    }

    /**
     * Reads the types that are not known yet or can have changed. Call this regularly.
     */
    void refresh(List<Server> servers) {
        entries.keySet().retainAll(Set.copyOf(servers));
        servers.forEach(this::update);
        servers.stream()
                .filter(server -> isNeeded(entries.get(server)))
                .limit(AT_ONCE - running)
                .forEach(this::read);
    }

    private void update(Server server) {
        Entry entry = entries.computeIfAbsent(server, added -> new Entry());
        Source source = Source.of(server.profile());
        if (!source.equals(entry.source)) {
            entry.source = source;
            entry.type = null;
            entry.reading = null;
            entry.outdated = true;
        }
        boolean busy = server.isBusy();
        boolean active = server.process().state().isActive();
        // Other work may have changed the files, and the user may have replaced them before the start.
        if (entry.busy && !busy || active && !entry.active) {
            entry.outdated = true;
        }
        entry.busy = busy;
        entry.active = active;
    }

    /**
     * Windows cannot delete files while they are read, so a busy server has to wait.
     */
    private static boolean isNeeded(Entry entry) {
        return entry.outdated && entry.reading == null && !entry.busy;
    }

    private void read(Server server) {
        Entry entry = entries.get(server);
        ServerProfile profile = server.profile();
        Reading started = new Reading();
        entry.reading = started;
        entry.outdated = false;
        running++;
        background.run(
                () -> ServerType.of(detector.apply(profile)).orElse(null),
                type -> finish(entry, started, type),
                error -> {
                    try (var _ = LogScope.of(profile)) {
                        LOG.error("The type of the server was not detected", error);
                    }
                    finish(entry, started, null);
                }
        );
    }

    private void finish(Entry entry, Reading finished, ServerType type) {
        running--;
        if (entry.reading == finished) {
            entry.reading = null;
            entry.type = type;
        }
    }
}
