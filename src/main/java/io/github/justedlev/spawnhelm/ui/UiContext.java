package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.download.VersionCatalog;
import io.github.justedlev.spawnhelm.model.ModSource;
import io.github.justedlev.spawnhelm.mods.catalog.ModSources;
import io.github.justedlev.spawnhelm.mods.catalog.ServerMods;
import io.github.justedlev.spawnhelm.server.ServerBackups;
import io.github.justedlev.spawnhelm.server.ServerManager;
import io.github.justedlev.spawnhelm.server.ServerSettings;
import io.github.justedlev.spawnhelm.update.Updater;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Services shared by the controllers.
 *
 * @param downloads        technical settings for new servers
 * @param serverSettings   technical settings of all servers
 * @param folderTimeout    how long to wait on Linux for the program that opens a folder
 * @param backups          everything that the user can do with backups
 * @param serversDirectory where new servers are created by default
 * @param saveModSources   saves and uses other sources of mods, and returns whether this worked
 * @param shortcuts        changed keyboard shortcuts by menu item
 * @param wrapLines        whether long lines in the console wrap
 * @param showPlayers      whether the list of players next to the console is open
 * @param showServers      whether the list of servers is open, and not only a narrow bar
 * @param themes           the look of the windows
 * @param releaseNotice    tells about a newer version of the application
 * @param updater          installs a newer version
 * @param unprotected      whether a second copy could use the same data, because the drive does not support locks
 */
public record UiContext(
        DownloadSettings downloads,
        ServerSettings serverSettings,
        Duration folderTimeout,
        ServerManager manager,
        ServerBackups backups,
        Path serversDirectory,
        VersionCatalog catalog,
        ServerMods mods,
        ModSources modSources,
        Predicate<List<ModSource>> saveModSources,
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
        Updater updater,
        boolean unprotected
) {
}
