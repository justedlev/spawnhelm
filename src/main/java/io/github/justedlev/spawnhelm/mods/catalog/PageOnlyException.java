package io.github.justedlev.spawnhelm.mods.catalog;

import io.github.justedlev.spawnhelm.UserException;
import lombok.Getter;

/**
 * The author of a mod allows downloads only from its page.
 */
@Getter
public final class PageOnlyException extends UserException {

    private final transient ModId project;

    PageOnlyException(ModId project, String title) {
        super("error.catalog.page-only", title, project.source().title());
        this.project = project;
    }

    /**
     * @param parent the title of the mod that needs this one
     */
    PageOnlyException(ModId project, String title, String parent) {
        super("error.catalog.page-only.dependency", parent, title, project.source().title());
        this.project = project;
    }
}
