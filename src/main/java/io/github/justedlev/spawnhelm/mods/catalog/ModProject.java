package io.github.justedlev.spawnhelm.mods.catalog;

import io.vavr.control.Try;
import lombok.With;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * A mod in the catalog, with all its versions.
 *
 * @param repository where the source code is, in the form of {@link #repository(String)}, or null if it is not known
 * @param others     the ids of the same mod in other sources, as far as they are known
 */
@With
public record ModProject(
        ModId id,
        String title,
        String description,
        String author,
        long downloads,
        String repository,
        List<ModId> others
) {

    /**
     * Whether this is the same mod in another source. The title alone is not enough, because different mods can share
     * it, and neither is the repository, because it can contain several mods.
     */
    boolean isSame(ModProject other) {
        return id.source() != other.id.source()
                && (others.contains(other.id) || other.others.contains(id) || QuiltLibraries.isSame(id, other.id)
                || repository != null && repository.equals(other.repository) && title.equalsIgnoreCase(other.title));
    }

    /**
     * Makes the addresses of a repository comparable. Authors often add a slash, or link to a page inside it.
     */
    static Optional<String> repository(String address) {
        return Try.of(() -> URI.create(address.trim()))
                .map(Optional::of)
                .recover(IllegalArgumentException.class, e -> Optional.empty())
                .get()
                .filter(uri -> uri.getHost() != null && uri.getPath() != null)
                .map(uri -> uri.getHost() + "/" + Arrays.stream(uri.getPath().split("/"))
                        .filter(part -> !part.isEmpty())
                        .limit(2)
                        .collect(Collectors.joining("/")))
                .map(text -> text.toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "").replaceFirst("\\.git$", ""))
                .filter(text -> text.chars().filter(character -> character == '/').count() == 2);
    }
}
