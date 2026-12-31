package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.DoubleConsumer;

/**
 * A service that provides servers of one type.
 */
public interface ServerSource {

    /**
     * A version of Minecraft.
     *
     * @param stable  whether the source recommends this version for normal use
     * @param details where the source describes this version, or null if it only has a list of builds
     * @param builds  the builds if the list of versions already contains them, or an empty list
     */
    record Version(String id, boolean stable, URI details, List<Build> builds) {

        public Version(String id, boolean stable, URI details) {
            this(id, stable, details, List.of());
        }
    }

    /**
     * A version of the server software for one version of Minecraft: a mod loader, or a build of a server.
     *
     * @param stable      whether the source recommends builds like this one for normal use
     * @param recommended whether this one is installed if the user does not choose. It is not always stable.
     * @param details     where the source provides this build
     */
    record Build(String id, boolean stable, boolean recommended, URI details) {
    }

    /**
     * @param jar         the file that starts the server: its {@code .jar} file, or the run script of Forge or NeoForge
     * @param javaVersion major Java version the server needs, or 0 if unknown
     */
    record Download(Path jar, int javaVersion) {
    }

    /**
     * Receives the share of the download that is complete, from 0 to 1. Called from the thread that downloads.
     */
    interface Progress extends DoubleConsumer {

        /**
         * The download is complete, and now an installer runs, which does not report how far it is.
         */
        default void installing() {
        }
    }

    /**
     * Returns all versions, newest first.
     */
    List<Version> versions() throws IOException, InterruptedException, UserException;

    /**
     * Returns the builds for a version, newest first. Exactly one of them is recommended. The list is empty if the
     * server has no version of its own, like the one from Mojang.
     */
    default List<Build> builds(Version version) throws IOException, InterruptedException, UserException {
        return version.builds();
    }

    /**
     * Downloads the server to the given directory, checks the file, and installs the server if it needs that. Never
     * uses another build than the given one. Interrupting the thread cancels it.
     *
     * @param build one of the builds for this version, or null if there are none
     */
    Download download(Version version, Build build, Path directory, Progress progress)
            throws IOException, InterruptedException, UserException;
}
