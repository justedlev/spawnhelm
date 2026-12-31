package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.download.FabricCatalog;
import io.github.justedlev.spawnhelm.download.ForgeCatalog;
import io.github.justedlev.spawnhelm.download.NeoForgeCatalog;
import io.github.justedlev.spawnhelm.download.PaperCatalog;
import io.github.justedlev.spawnhelm.download.PurpurCatalog;
import io.github.justedlev.spawnhelm.download.QuiltCatalog;
import io.github.justedlev.spawnhelm.download.ServerSource;
import io.github.justedlev.spawnhelm.mods.local.ServerSoftware;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The types of servers that can be created. The names are part of the text keys.
 */
@RequiredArgsConstructor
enum ServerType {

    VANILLA("fas-cube", null, UiContext::catalog),
    PAPER(
            "fas-file",
            ServerType.SERVER_BUILD,
            context -> new PaperCatalog(PaperCatalog.Project.PAPER, context.downloads())
    ),
    FOLIA(
            "fas-tree",
            ServerType.SERVER_BUILD,
            context -> new PaperCatalog(PaperCatalog.Project.FOLIA, context.downloads())
    ),
    PURPUR("fas-gem", ServerType.SERVER_BUILD, context -> new PurpurCatalog(context.downloads(), context.catalog())),
    FABRIC("fas-shirt", ServerType.LOADER_BUILD, context -> new FabricCatalog(context.downloads(), context.catalog())),
    QUILT("fas-scissors", ServerType.LOADER_BUILD, context -> new QuiltCatalog(context.downloads(), context.catalog())),
    FORGE("fas-hammer", ServerType.LOADER_BUILD, context -> new ForgeCatalog(context.downloads(), context.catalog())),
    NEOFORGE(
            "fas-fire",
            ServerType.LOADER_BUILD,
            context -> new NeoForgeCatalog(context.downloads(), context.catalog())
    );

    /**
     * For a server whose type is not known. It says nothing about the type.
     */
    static final String UNKNOWN_ICON = "fas-server";
    private static final String SERVER_BUILD = "create.build.server";
    private static final String LOADER_BUILD = "create.build.loader";

    /**
     * The name of an icon with a shape of its own, because colors alone are not enough. These are general symbols on
     * purpose, because the logos belong to the projects.
     */
    @Getter
    private final String icon;
    /**
     * The text key for what the user can choose besides the version of Minecraft, or null if the server has no version
     * of its own.
     */
    private final String buildName;
    private final Function<UiContext, ServerSource> source;

    /**
     * Returns the type that was found in the files of a server, or nothing if they do not tell it.
     */
    static Optional<ServerType> of(ServerSoftware software) {
        return Stream.of(values()).filter(type -> type.name().equalsIgnoreCase(software.type())).findFirst();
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
        return Optional.ofNullable(buildName);
    }

    /**
     * Creates the service that offers the versions of this type and downloads them.
     */
    ServerSource source(UiContext context) {
        return source.apply(context);
    }
}
