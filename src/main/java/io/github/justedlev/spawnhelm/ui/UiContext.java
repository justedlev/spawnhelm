package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.Configuration;
import io.github.justedlev.spawnhelm.download.VersionCatalog;
import io.github.justedlev.spawnhelm.mods.catalog.ServerMods;
import io.github.justedlev.spawnhelm.server.ServerManager;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Services shared by the controllers.
 *
 * @param configuration    technical settings
 * @param serversDirectory where new servers are created by default
 * @param shortcuts        changed keyboard shortcuts by menu item
 * @param wrapLines        whether long lines in the console wrap
 * @param showPlayers      whether the list of players next to the console is open
 * @param showServers      whether the list of servers is open, and not only a narrow bar
 * @param themes           the look of the windows
 * @param releaseNotice    tells about a newer version of the application
 * @param unprotected      whether a second copy could use the same data, because the drive does not support locks
 */
public record UiContext(
        Configuration configuration,
        ServerManager manager,
        Path serversDirectory,
        VersionCatalog catalog,
        ServerMods mods,
        Background background,
        Texts texts,
        Dialogs dialogs,
        Consumer<String> openDocument,
        Consumer<String> changeLanguage,
        Map<String, String> shortcuts,
        Consumer<Map<String, String>> saveShortcuts,
        boolean wrapLines,
        Consumer<Boolean> saveWrapLines,
        boolean showPlayers,
        Consumer<Boolean> saveShowPlayers,
        boolean showServers,
        Consumer<Boolean> saveShowServers,
        Themes themes,
        ReleaseNotice releaseNotice,
        boolean unprotected
) {
}
