package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.model.ModSource;

/**
 * Identifies a mod or one of its versions. The value is only unique within one source.
 */
public record ModId(ModSource source, String value) {

    /**
     * The address of the page, if this is the id of a mod.
     */
    public String page() {
        return source.pages() + value;
    }
}
