package io.github.justedlev.spawnhelm.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * A service that offers mods. The names are saved, so do not change them. If a mod is in several sources, the first one
 * here is used.
 */
@Getter
@RequiredArgsConstructor
public enum ModSource {

    /**
     * The only one that is used if the user has not chosen any, because older versions only had this source.
     */
    MODRINTH("Modrinth", "https://modrinth.com/mod/", false),
    CURSEFORGE("CurseForge", "https://www.curseforge.com/projects/", true);

    private final String title;
    /**
     * The address of the page of a mod, without its id.
     */
    private final String pages;
    /**
     * Whether requests need a key that the user gets from the service.
     */
    private final boolean keyNeeded;
}
