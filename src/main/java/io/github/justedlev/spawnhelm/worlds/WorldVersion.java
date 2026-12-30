package io.github.justedlev.spawnhelm.worlds;

import io.github.justedlev.spawnhelm.download.ServerSource.Version;

import java.lang.module.ModuleDescriptor;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The version of Minecraft that saved a world, and the servers that can open it. An older version can damage a world,
 * so a server is only offered if it is certainly not older.
 *
 * @param name   for example {@code 1.21.4}, {@code 25w14a}, or {@code 1.21.11 Pre-Release 1}. It can differ from the
 *               one in the lists of versions, which is {@code 1.21.11-pre1}.
 * @param series other than {@value #MAIN_SERIES} for experiments that no later version continues
 */
public record WorldVersion(String name, String series) {

    static final String MAIN_SERIES = "main";
    private static final Pattern RELEASE = Pattern.compile("\\d+(?:\\.\\d+)+");
    /**
     * A version before a release, which that release and all later ones can open.
     */
    private static final Pattern BEFORE_RELEASE = Pattern.compile(
            "(" + RELEASE.pattern() + ")(?:[ -](?:pre|rc|release candidate|snapshot).*)?",
            Pattern.CASE_INSENSITIVE
    );
    /**
     * Until 2025, the names of snapshots did not contain the next release.
     */
    private static final Pattern WEEKLY = Pattern.compile("(\\d\\d)w\\d\\d[a-z]");
    /**
     * The first release after the snapshots that save their version. Without it, 1.8.9 would seem to be newer than most
     * snapshots of 1.9, because it was published later. This has not happened with any other weekly snapshot.
     */
    private static final String FIRST_WITH_VERSION = "1.9";
    /**
     * Older servers only understand numbers for the difficulty and the game mode in {@code server.properties}.
     */
    private static final String FIRST_WITH_NAMES = "1.14";
    private static final int FIRST_YEAR_WITH_NAMES = 19;
    private static final Comparator<String> BY_NUMBER = Comparator.comparing(ModuleDescriptor.Version::parse);

    /**
     * Returns the versions that can open the world: the same one, and later releases.
     *
     * @param offered   the versions of a type of server, newest first. The order stays.
     * @param published all versions from Mojang, newest first
     */
    public List<Version> fitting(List<Version> offered, List<Version> published) {
        Matcher release = BEFORE_RELEASE.matcher(name);
        boolean main = series.equals(MAIN_SERIES);
        if (main && release.matches()) {
            String oldest = release.group(1);
            return offered.stream().filter(version -> isSame(version) || isAtLeast(version.id(), oldest)).toList();
        }
        List<String> later = main && WEEKLY.matcher(name).matches() ? publishedLater(published) : List.of();
        return offered.stream()
                .filter(version -> isSame(version)
                        || later.contains(version.id()) && isAtLeast(version.id(), FIRST_WITH_VERSION))
                .toList();
    }

    /**
     * Returns nothing if this version is not in the list.
     */
    private List<String> publishedLater(List<Version> published) {
        return IntStream.range(0, published.size())
                .filter(index -> isSame(published.get(index)))
                .boxed()
                .findFirst()
                .map(index -> published.subList(0, index).stream().map(Version::id).toList())
                .orElse(List.of());
    }

    /**
     * Whether this is the version that saved the world, so nothing in the world has to be upgraded.
     */
    public boolean isSame(Version version) {
        return normalize(version.id()).equals(normalize(name));
    }

    private static String normalize(String version) {
        return version.toLowerCase(Locale.ROOT)
                .replace("pre-release", "pre")
                .replace("release candidate", "rc")
                .replaceAll("[ -]", "");
    }

    /**
     * Whether this is a final version of Minecraft, and not a snapshot.
     */
    public static boolean isRelease(Version version) {
        return RELEASE.matcher(version.id()).matches();
    }

    /**
     * Whether a server understands names such as {@code hard} in {@code server.properties}. All versions understand
     * numbers.
     */
    public static boolean understandsNames(String version) {
        Matcher weekly = WEEKLY.matcher(version);
        if (weekly.matches()) {
            return Integer.parseInt(weekly.group(1)) >= FIRST_YEAR_WITH_NAMES;
        }
        return Optional.of(BEFORE_RELEASE.matcher(version))
                .filter(Matcher::matches)
                .filter(release -> isAtLeast(release.group(1), FIRST_WITH_NAMES))
                .isPresent();
    }

    private static boolean isAtLeast(String version, String release) {
        return RELEASE.matcher(version).matches() && BY_NUMBER.compare(version, release) >= 0;
    }
}
