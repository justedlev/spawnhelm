package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.KeyFile;
import io.github.justedlev.spawnhelm.model.ModSource;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * The sources that the user has turned on. The interface changes them while other threads use the catalog.
 */
@RequiredArgsConstructor
public final class ModSources {

    /**
     * The key for CurseForge.
     */
    @Getter
    private final KeyFile key;
    @Getter
    private volatile Set<ModSource> enabled = Set.of(ModSource.MODRINTH);

    public void enable(Collection<ModSource> sources) {
        Set<ModSource> chosen = EnumSet.noneOf(ModSource.class);
        chosen.addAll(sources);
        enabled = Collections.unmodifiableSet(chosen);
    }

    String requireKey() throws IOException, UserException {
        return key.load().orElseThrow(() -> new UserException("error.catalog.key-missing"));
    }
}
