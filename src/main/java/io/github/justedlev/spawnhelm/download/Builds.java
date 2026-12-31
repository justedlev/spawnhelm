package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.ServerSource.Build;
import io.github.justedlev.spawnhelm.download.ServerSource.Version;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.util.List;
import java.util.stream.IntStream;

/**
 * What the sources have in common when they offer builds.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Builds {

    private static final int NOT_FOUND = 404;

    /**
     * Requests something that belongs to a build.
     */
    interface Request<T> {
        T send() throws IOException, InterruptedException, UserException;
    }

    /**
     * Recommends the first stable build, or the first one if none is stable.
     */
    static List<Build> recommendStable(List<Build> builds) {
        int stable = IntStream.range(0, builds.size())
                .filter(index -> builds.get(index).stable())
                .findFirst()
                .orElse(0);
        return recommend(builds, stable);
    }

    /**
     * Recommends the build at an index of the list.
     */
    static List<Build> recommend(List<Build> builds, int recommended) {
        return IntStream.range(0, builds.size())
                .mapToObj(index -> {
                    Build build = builds.get(index);
                    return new Build(build.id(), build.stable(), index == recommended, build.details());
                })
                .toList();
    }

    /**
     * Explains to the user if there is nothing to choose from.
     */
    static List<Build> requireAny(Version version, List<Build> builds) throws UserException {
        if (builds.isEmpty()) {
            throw new UserException("error.download.no-build", version.id());
        }
        return builds;
    }

    /**
     * Explains to the user if the service does not have the build anymore.
     */
    static <T> T request(Version version, Build build, Request<T> request)
            throws IOException, InterruptedException, UserException {
        return request(version, build, NOT_FOUND, request);
    }

    /**
     * @param missing the status with which the service answers if it does not have the build
     */
    static <T> T request(Version version, Build build, int missing, Request<T> request)
            throws IOException, InterruptedException, UserException {
        try {
            return request.send();
        } catch (Downloader.StatusException e) {
            if (e.status() != missing) {
                throw e;
            }
            UserException failure = new UserException("error.download.build-gone", build.id(), version.id());
            failure.initCause(e);
            throw failure;
        }
    }
}
