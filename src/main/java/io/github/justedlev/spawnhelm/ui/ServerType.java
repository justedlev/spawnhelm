package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.FabricCatalog;
import io.github.justedlev.spawnhelm.download.ForgeCatalog;
import io.github.justedlev.spawnhelm.download.NeoForgeCatalog;
import io.github.justedlev.spawnhelm.download.PaperCatalog;
import io.github.justedlev.spawnhelm.download.PurpurCatalog;
import io.github.justedlev.spawnhelm.download.QuiltCatalog;
import io.github.justedlev.spawnhelm.download.ServerSource;

import java.util.Locale;

/**
 * The types of servers that can be created. The names are part of the text keys.
 */
enum ServerType {

    VANILLA, PAPER, FOLIA, PURPUR, FABRIC, QUILT, FORGE, NEOFORGE;

    /**
     * Adds the name of this type to a text key.
     */
    String key(String prefix) {
        return prefix + "." + name().toLowerCase(Locale.ROOT);
    }

    ServerSource source(UiContext context) {
        return switch (this) {
            case VANILLA -> context.catalog();
            case PAPER -> new PaperCatalog(PaperCatalog.Project.PAPER, context.downloads());
            case FOLIA -> new PaperCatalog(PaperCatalog.Project.FOLIA, context.downloads());
            case PURPUR -> new PurpurCatalog(context.downloads(), context.catalog());
            case FABRIC -> new FabricCatalog(context.downloads(), context.catalog());
            case QUILT -> new QuiltCatalog(context.downloads(), context.catalog());
            case FORGE -> new ForgeCatalog(context.downloads(), context.catalog());
            case NEOFORGE -> new NeoForgeCatalog(context.downloads(), context.catalog());
        };
    }
}
