package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.download.FabricCatalog;
import io.github.justedlev.spawnkeeper.download.ForgeCatalog;
import io.github.justedlev.spawnkeeper.download.NeoForgeCatalog;
import io.github.justedlev.spawnkeeper.download.PaperCatalog;
import io.github.justedlev.spawnkeeper.download.PurpurCatalog;
import io.github.justedlev.spawnkeeper.download.QuiltCatalog;
import io.github.justedlev.spawnkeeper.download.ServerSource;
import io.github.justedlev.spawnkeeper.download.ServiceAddresses;
import io.github.justedlev.spawnkeeper.download.VersionCatalog;

import java.time.Duration;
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
        ServiceAddresses services = context.configuration().services();
        Duration stallTimeout = context.configuration().stallTimeout();
        VersionCatalog minecraft = context.catalog();
        return switch (this) {
            case VANILLA -> minecraft;
            case PAPER -> new PaperCatalog(PaperCatalog.Project.PAPER, services.paper(), stallTimeout);
            case FOLIA -> new PaperCatalog(PaperCatalog.Project.FOLIA, services.paper(), stallTimeout);
            case PURPUR -> new PurpurCatalog(services.purpur(), minecraft, stallTimeout);
            case FABRIC -> new FabricCatalog(services.fabric(), minecraft, stallTimeout);
            case QUILT -> new QuiltCatalog(services.quilt(), minecraft, stallTimeout);
            case FORGE -> new ForgeCatalog(services.forge(), services.forgePromotions(), minecraft, stallTimeout);
            case NEOFORGE -> new NeoForgeCatalog(services.neoForge(), minecraft, stallTimeout);
        };
    }
}
