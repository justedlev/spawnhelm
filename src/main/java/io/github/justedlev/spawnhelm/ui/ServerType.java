package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.FabricCatalog;
import io.github.justedlev.spawnhelm.download.ForgeCatalog;
import io.github.justedlev.spawnhelm.download.NeoForgeCatalog;
import io.github.justedlev.spawnhelm.download.PaperCatalog;
import io.github.justedlev.spawnhelm.download.PurpurCatalog;
import io.github.justedlev.spawnhelm.download.QuiltCatalog;
import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;

import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The types of servers that can be created. The names are part of the text keys.
 */
enum ServerType {

    VANILLA, PAPER, FOLIA, PURPUR, FABRIC, QUILT, FORGE, NEOFORGE;

    /**
     * For a server whose type is not known. It says nothing about the type.
     */
    static final String UNKNOWN_ICON = "fas-server";

    /**
     * Returns the type that was found in the files of a server, or nothing if they do not tell it.
     */
    static Optional<ServerType> of(ServerSoftware software) {
        return Stream.of(values()).filter(type -> type.name().equalsIgnoreCase(software.type())).findFirst();
    }

    /**
     * The name of an icon with a shape of its own, because colors alone are not enough. These are general symbols on
     * purpose, because the logos belong to the projects.
     */
    String icon() {
        return switch (this) {
            case VANILLA -> "fas-cube";
            case PAPER -> "fas-file";
            case FOLIA -> "fas-tree";
            case PURPUR -> "fas-gem";
            case FABRIC -> "fas-shirt";
            case QUILT -> "fas-scissors";
            case FORGE -> "fas-hammer";
            case NEOFORGE -> "fas-fire";
        };
    }

    /**
     * The name as the user sees it.
     */
    String title(Texts texts) {
        return texts.get(key("create.type"));
    }

    /**
     * Adds the name of this type to a text key.
     */
    String key(String prefix) {
        return prefix + "." + name().toLowerCase(Locale.ROOT);
    }

    /**
     * Returns the text key for what the user can choose besides the version of Minecraft, or nothing if the server has
     * no version of its own.
     */
    Optional<String> buildName() {
        return switch (this) {
            case VANILLA -> Optional.empty();
            case PAPER, FOLIA, PURPUR -> Optional.of("create.build.server");
            case FABRIC, QUILT, FORGE, NEOFORGE -> Optional.of("create.build.loader");
        };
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
