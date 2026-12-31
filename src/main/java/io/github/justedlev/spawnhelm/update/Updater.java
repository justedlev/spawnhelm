package io.github.justedlev.spawnhelm.update;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.DownloadSettings;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.download.ReleaseDownload;
import io.github.justedlev.spawnhelm.files.TransferProgress;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Optional;

/**
 * Replaces this copy of Spawnhelm with a newer version. It never does anything by itself: the interface asks the user
 * before each step.
 */
@Slf4j
public final class Updater {

    /**
     * How much of the progress the download gets if something has to be extracted afterwards.
     */
    private static final double DOWNLOAD_SHARE = 0.7;

    /**
     * Null if this copy does not know how it was installed.
     */
    private final InstalledCopy copy;
    /**
     * Null if this copy is not portable.
     */
    private final PortableFolder portable;
    private final ReleaseDownload download;
    private final Path programs;

    /**
     * @param copy     null if this copy does not know how it was installed. Nothing is offered then.
     * @param address  where the files of all releases are
     * @param programs the folder with the package managers of Linux. Not the search path, because these programs get
     *                 administrator rights.
     */
    public Updater(InstalledCopy copy, Downloader downloader, URI address, Path programs) {
        this.copy = copy;
        portable = copy != null && copy.type().isPortable() ? new PortableFolder(copy) : null;
        download = new ReleaseDownload(downloader, address);
        this.programs = programs;
    }

    /**
     * The updater of the copy that is running.
     */
    public static Updater create(DownloadSettings settings) {
        return new Updater(
                InstalledCopy.current().orElse(null),
                // The same name as for the check, so that the download does not tell more.
                new Downloader("Spawnhelm", settings.stallTimeout()),
                ReleaseDownload.ADDRESS,
                Path.of("/usr/bin")
        );
    }

    /**
     * Finds the file of a release that fits this copy.
     */
    public Optional<Release.File> find(Release release) {
        return Optional.ofNullable(copy)
                .map(installed -> installed.type().fileName(release.version()))
                .flatMap(name -> release.files().stream()
                        .filter(file -> file.name().equals(name))
                        .findFirst());
    }

    /**
     * Whether the system will ask for administrator rights.
     */
    public boolean needsAdministrator() {
        return copy != null && !copy.type().isPortable() && !copy.type().isWindows();
    }

    /**
     * Downloads and checks a new version. A failure deletes everything again.
     *
     * @param file the result of {@link #find}
     */
    public PreparedUpdate prepare(Release release, Release.File file, TransferProgress progress)
            throws IOException, InterruptedException, UserException {
        return portable == null
                ? preparePackage(release, file, progress) : preparePortable(release, file, progress);
    }

    private PreparedUpdate preparePackage(Release release, Release.File file, TransferProgress progress)
            throws IOException, InterruptedException, UserException {
        PackageUpdate.checkPossible(copy.type(), programs);
        // Other users cannot open or replace this folder, so the package stays the one that was checked.
        Path folder = Files.createTempDirectory("spawnhelm-update-");
        Path target = folder.resolve(file.name());
        boolean complete = false;
        try {
            download.save(release.version(), file, target, progress);
            complete = true;
            return new PackageUpdate(copy, release.version(), file, target, programs);
        } finally {
            if (!complete) {
                Files.deleteIfExists(folder);
            }
        }
    }

    private PreparedUpdate preparePortable(Release release, Release.File file, TransferProgress progress)
            throws IOException, InterruptedException, UserException {
        // On the same drive, because the computer may only have been borrowed.
        Path folder = portable.prepare(release.version());
        Path archive = folder.resolve("download.tmp");
        boolean complete = false;
        try {
            download.save(release.version(), file, archive, share -> progress.accept(share * DOWNLOAD_SHARE));
            PreparedUpdate update = PortableUpdate.extract(
                    copy,
                    portable,
                    release.version(),
                    folder,
                    archive,
                    PortableUpdate::check,
                    share -> progress.accept(DOWNLOAD_SHARE + share * (1 - DOWNLOAD_SHARE))
            );
            Files.delete(archive);
            complete = true;
            return update;
        } finally {
            if (!complete) {
                discard(folder);
            }
        }
    }

    private void discard(Path folder) {
        try {
            portable.discard(folder);
        } catch (IOException e) {
            // The next start tries it again. The reason of the failure is more useful to the user.
            LOG.warn("The unfinished update was not deleted completely", e);
        }
    }

    /**
     * Deletes the files of versions that the portable version does not use anymore. Call it in the background after the
     * window has opened, so that they are still there if this version does not start.
     *
     * @param programs the Java programs that the servers use
     */
    public void deleteOldVersions(Collection<Path> programs) throws IOException {
        if (portable != null) {
            portable.deleteOldVersions(Path.of(System.getProperty("java.home")), programs);
        }
    }
}
