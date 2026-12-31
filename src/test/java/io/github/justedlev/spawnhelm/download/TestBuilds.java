package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Download;
import io.github.justedlev.spawnhelm.download.ServerSource.Progress;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Chooses builds like a user would.
 */
final class TestBuilds {

    private TestBuilds() {
    }

    /**
     * Downloads what is installed if the user does not choose a build.
     */
    static Download download(ServerSource source, Version version, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException {
        List<Build> builds = source.builds(version);
        return source.download(version, builds.isEmpty() ? null : recommended(builds), directory, progress);
    }

    static Build recommended(List<Build> builds) {
        List<Build> recommended = builds.stream().filter(Build::recommended).toList();
        assertEquals(1, recommended.size(), () -> "Recommended: " + recommended);
        return recommended.getFirst();
    }

    static Build find(ServerSource source, Version version, String id) throws Exception {
        return source.builds(version).stream().filter(build -> build.id().equals(id)).findFirst().orElseThrow();
    }

    static List<String> ids(List<Build> builds) {
        return builds.stream().map(Build::id).toList();
    }

    static List<String> stable(List<Build> builds) {
        return builds.stream().filter(Build::stable).map(Build::id).toList();
    }
}
