package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.ModFile;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Finds the same mod in files from different sources. They have different project ids there, but the mod itself has the
 * same id, and many loaders refuse to start with two of them.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class DuplicateMods {

    /**
     * @param added new files, with the names that the user knows
     * @param kept  the files that stay next to them
     */
    static void check(Loader loader, Map<Path, String> added, List<Path> kept) throws UserException {
        List<ModFile> known = new ArrayList<>(kept.stream()
                .map(file -> read(file, loader))
                .flatMap(Optional::stream)
                .toList());
        for (Map.Entry<Path, String> file : added.entrySet()) {
            Optional<ModFile> mod = read(file.getKey(), loader);
            Optional<ModFile> same = mod.flatMap(read -> known.stream().filter(read::sharesIdWith).findFirst());
            if (same.isPresent()) {
                throw new UserException(
                        "error.catalog.duplicate",
                        file.getValue(),
                        added.getOrDefault(same.get().file(), same.get().fileName())
                );
            }
            mod.ifPresent(known::add);
        }
    }

    /**
     * Returns nothing for a file that does not describe itself, which is not a reason to refuse it.
     */
    private static Optional<ModFile> read(Path file, Loader loader) {
        return Try.of(() -> ModFile.read(file, loader))
                .map(Optional::of)
                .recover(IOException.class, e -> Optional.empty())
                .get();
    }
}
