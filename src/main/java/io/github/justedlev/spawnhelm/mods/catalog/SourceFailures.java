package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.model.ModSource;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * The sources that did not answer during one task. They are not asked again, so the user does not have to wait for them
 * several times.
 */
final class SourceFailures {

    private final Map<ModSource, Exception> failures = new EnumMap<>(ModSource.class);

    void add(ModSource source, Exception failure) {
        failures.put(source, failure);
    }

    boolean contains(ModSource source) {
        return failures.containsKey(source);
    }

    Map<ModSource, Exception> all() {
        return Collections.unmodifiableMap(new EnumMap<>(failures));
    }

    /**
     * Does nothing if one of these sources still works.
     */
    void throwIfAllFailed(Collection<ModSource> sources) throws IOException, UserException {
        if (!failures.keySet().containsAll(sources)) {
            return;
        }
        Exception first = failures.values().iterator().next();
        if (first instanceof UserException problem) {
            throw problem;
        }
        throw first instanceof IOException problem ? problem : new IOException(first);
    }
}
