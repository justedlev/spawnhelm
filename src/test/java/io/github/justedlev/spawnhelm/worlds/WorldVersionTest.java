package io.github.justedlev.spawnhelm.worlds;

import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldVersionTest {

    /**
     * In the order of Mojang: 1.8.9 was published after the first snapshots of 1.9.
     */
    private static final List<Version> PUBLISHED = versions(
            "26.2 26.2-pre-1 26.1.1 26w14a 26.1 26.1-rc-1 26.1-snapshot-1 1.21.11 1.21.11-rc1 1.21.11-pre1 25w46a "
                    + "1.21.10 1.21.9 1.10 1.9 15w51b 1.8.9 15w32a 1.8.8");

    private static List<Version> versions(String ids) {
        return Arrays.stream(ids.split(" ")).map(id -> new Version(id, true, null)).toList();
    }

    private static List<String> fitting(String name, String series, List<Version> offered) {
        return new WorldVersion(name, series).fitting(offered, PUBLISHED).stream().map(Version::id).toList();
    }

    @ParameterizedTest
    @CsvSource({
            "1.21.10, 26.2 26.1.1 26.1 1.21.11 1.21.10",
            "26.1.1, 26.2 26.1.1",
            // A world of a snapshot fits the release after it, but not other snapshots, whose order is not certain.
            "1.21.11 Pre-Release 1, 26.2 26.1.1 26.1 1.21.11 1.21.11-pre1",
            "1.21.11 Release Candidate 1, 26.2 26.1.1 26.1 1.21.11 1.21.11-rc1",
            "26.1 Snapshot 1, 26.2 26.1.1 26.1 26.1-snapshot-1",
            "26.1-snapshot-1, 26.2 26.1.1 26.1 26.1-snapshot-1",
            "25w46a, 26.2 26.1.1 26.1 1.21.11 25w46a",
            "15w32a, 26.2 26.1.1 26.1 1.21.11 1.21.10 1.21.9 1.10 1.9 15w32a",
            "27.1, ''",
            "25w01a, ''",
            "Something else, ''"
    })
    void offersNoOlderVersion(String name, String expected) {
        assertEquals(
                Arrays.stream(expected.split(" ")).filter(id -> !id.isEmpty()).toList(),
                fitting(name, WorldVersion.MAIN_SERIES, PUBLISHED)
        );
    }

    /**
     * Such a type of server often begins later or ends earlier than Minecraft.
     */
    @Test
    void offersOnlyWhatTheTypeHas() {
        List<Version> forge = versions("1.21.11 1.21.9 1.9");
        assertEquals(List.of("1.21.11"), fitting("1.21.10", WorldVersion.MAIN_SERIES, forge));
        assertEquals(List.of("1.21.11"), fitting("25w46a", WorldVersion.MAIN_SERIES, forge));
        assertEquals(List.of(), fitting("26.1", WorldVersion.MAIN_SERIES, forge));
    }

    @Test
    void experimentsFitOnlyThemselves() {
        assertEquals(List.of("26w14a"), fitting("26w14a", "april", PUBLISHED));
        assertEquals(List.of("1.21.10"), fitting("1.21.10", "experiment", PUBLISHED));
    }

    @Test
    void recognizesReleases() {
        assertEquals(
                List.of("26.2", "26.1.1", "26.1", "1.21.11", "1.21.10", "1.21.9", "1.10", "1.9", "1.8.9", "1.8.8"),
                PUBLISHED.stream().filter(WorldVersion::isRelease).map(Version::id).toList()
        );
    }

    @Test
    void knowsWhichServersUnderstandNames() {
        for (String version : List.of(
                "1.14",
                "1.21.11",
                "26.2",
                "26.2-pre-1",
                "25w46a",
                "19w14b",
                "1.14 Pre-Release 1"
        )) {
            assertTrue(WorldVersion.understandsNames(version), version);
        }
        for (String version : List.of("1.13.2", "1.9", "18w22c", "15w51b", "unknown")) {
            assertFalse(WorldVersion.understandsNames(version), version);
        }
    }
}
