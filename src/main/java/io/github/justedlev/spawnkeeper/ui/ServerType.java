package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.download.FabricCatalog;
import io.github.justedlev.spawnkeeper.download.ForgeCatalog;
import io.github.justedlev.spawnkeeper.download.NeoForgeCatalog;
import io.github.justedlev.spawnkeeper.download.PaperCatalog;
import io.github.justedlev.spawnkeeper.download.PurpurCatalog;
import io.github.justedlev.spawnkeeper.download.QuiltCatalog;
import io.github.justedlev.spawnkeeper.download.ServerSource;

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
            case PAPER -> new PaperCatalog(PaperCatalog.Project.PAPER, context.configuration());
            case FOLIA -> new PaperCatalog(PaperCatalog.Project.FOLIA, context.configuration());
            case PURPUR -> new PurpurCatalog(context.configuration(), context.catalog());
            case FABRIC -> new FabricCatalog(context.configuration(), context.catalog());
            case QUILT -> new QuiltCatalog(context.configuration(), context.catalog());
            case FORGE -> new ForgeCatalog(context.configuration(), context.catalog());
            case NEOFORGE -> new NeoForgeCatalog(context.configuration(), context.catalog());
        };
    }
}
