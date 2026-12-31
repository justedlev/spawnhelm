package io.github.justedlev.spawnhelm.download;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns the Markdown that release-please writes into plain text. Anything else in it stays as it is.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ReleaseNotes {

    /**
     * The headline with the version and the date.
     */
    private static final Pattern TITLE = Pattern.compile("##? \\[?\\d+\\.\\d+\\.\\d+.*");
    /**
     * Links to commits and issues, such as {@code ([#12](https://...))}. They say nothing about the change.
     */
    private static final Pattern REFERENCE =
            Pattern.compile("(?:,? (?:refs|closes|fixes))? ?\\(?\\[(?:#\\d+|[0-9a-f]{7,40})]\\([^()\\s]*\\)\\)?");
    private static final Pattern LINK = Pattern.compile("\\[([^\\[\\]]+)]\\([^()\\s]*\\)");
    private static final Pattern HEADING = Pattern.compile("^#+ ");
    private static final Pattern ITEM = Pattern.compile("^\\* ");

    static String plain(String markdown) {
        return markdown.lines()
                .filter(line -> !TITLE.matcher(line).matches())
                .map(ReleaseNotes::plainLine)
                .collect(Collectors.joining("\n"))
                .replaceAll("\n{3,}", "\n\n")
                .strip();
    }

    private static String plainLine(String line) {
        String text = REFERENCE.matcher(line).replaceAll("");
        text = LINK.matcher(text).replaceAll("$1");
        text = HEADING.matcher(text).replaceFirst("");
        return ITEM.matcher(text).replaceFirst("• ").replace("**", "").stripTrailing();
    }
}
