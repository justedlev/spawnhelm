package io.github.justedlev.spawnkeeper.download;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.regex.Pattern;

/**
 * Turns the description of a release, which release-please writes in Markdown, into plain text.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ReleaseChanges {

    private static final int MAX_LENGTH = 20_000;
    private static final String LINK = "\\[([^\\[\\]]*)]\\([^()\\s]*\\)";
    /**
     * Links to pull requests, commits, and issues, which only help on GitHub.
     */
    private static final Pattern REFERENCES = Pattern.compile(
            " ?\\(" + LINK + "\\)|,? (?:refs|closes|fixes)(?:,? " + LINK + ")+", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LINKS = Pattern.compile(LINK);
    /**
     * Also removes the pictograms before the text, because not every font has them.
     */
    private static final Pattern HEADINGS = Pattern.compile("(?m)^#+[^\\p{L}\\p{N}\\[\\n]*");
    private static final Pattern ITEMS = Pattern.compile("(?m)^[*-] +");
    private static final Pattern BLANK_LINES = Pattern.compile("\\n{3,}");

    static String plainText(String markdown) {
        // The text comes from the internet, so it is not trusted to be short.
        String text = markdown.substring(0, Math.min(markdown.length(), MAX_LENGTH)).replace("\r", "");
        text = REFERENCES.matcher(text).replaceAll("");
        text = LINKS.matcher(text).replaceAll("$1");
        text = HEADINGS.matcher(text).replaceAll("");
        text = ITEMS.matcher(text).replaceAll("• ");
        text = text.replace("**", "").replace("`", "");
        return BLANK_LINES.matcher(text).replaceAll("\n\n").strip();
    }
}
