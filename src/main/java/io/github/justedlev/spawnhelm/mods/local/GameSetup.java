package io.github.justedlev.spawnhelm.mods.local;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The mod loader and Minecraft version of a client or server.
 *
 * @param minecraftVersion an empty string if it is not known
 * @param loaderVersion    an empty string if it is not known. It comes from files that anyone can have changed, so only
 *                         compare it with versions from another source.
 */
public record GameSetup(Loader loader, String minecraftVersion, String loaderVersion) {

    public static final GameSetup UNKNOWN = new GameSetup(Loader.UNKNOWN, "");

    public GameSetup(Loader loader, String minecraftVersion) {
        this(loader, minecraftVersion, "");
    }

    /**
     * A problem to show to the user. The key refers to a text in the {@code i18n} resource bundle.
     */
    public record Warning(String key, List<Object> arguments) {

        private static Warning of(String key, Object... arguments) {
            return new Warning(key, List.of(arguments));
        }
    }

    /**
     * Fills in what is not known here.
     */
    GameSetup or(GameSetup other) {
        Loader known = loader.isKnown() ? loader : other.loader;
        return new GameSetup(
                known,
                minecraftVersion.isEmpty() ? other.minecraftVersion : minecraftVersion,
                loaderVersionOf(known).or(() -> other.loaderVersionOf(known)).orElse("")
        );
    }

    /**
     * The version, if it belongs to this loader and not to another one.
     */
    private Optional<String> loaderVersionOf(Loader wanted) {
        return Optional.of(loaderVersion).filter(version -> loader == wanted && !version.isEmpty());
    }

    /**
     * Reasons why mods of the client may not work on the server.
     */
    public static List<Warning> compare(GameSetup client, GameSetup server) {
        return Stream.of(
                compareLoaders(client.loader, server.loader),
                compareVersions(client.minecraftVersion, server.minecraftVersion)
        ).flatMap(Optional::stream).toList();
    }

    private static Optional<Warning> compareLoaders(Loader client, Loader server) {
        if (server == Loader.NONE) {
            return Optional.of(Warning.of("mods.warning.loader.none"));
        }
        if (!server.isKnown()) {
            return Optional.of(Warning.of("mods.warning.loader.server"));
        }
        if (!client.isKnown()) {
            return Optional.of(Warning.of("mods.warning.loader.client", server.title()));
        }
        return Optional.of(client)
                .filter(loader -> !server.loads(loader))
                .map(loader -> Warning.of("mods.warning.loader.different", loader.title(), server.title()));
    }

    private static Optional<Warning> compareVersions(String client, String server) {
        if (server.isEmpty()) {
            return Optional.of(Warning.of("mods.warning.version.server"));
        }
        if (client.isEmpty()) {
            return Optional.of(Warning.of("mods.warning.version.client", server));
        }
        return Optional.of(client)
                .filter(version -> !version.equals(server))
                .map(version -> Warning.of("mods.warning.version.different", version, server));
    }
}
