package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.ServerLayout;
import io.github.justedlev.spawnhelm.mods.local.ClientScan;
import io.github.justedlev.spawnhelm.mods.local.Loader;
import io.github.justedlev.spawnhelm.mods.local.ModFile;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Copies mods from a client to a server: all of them, or none if something fails. It belongs to this package because
 * only a stopped and reserved server, or one that is not in the list yet, may get them.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ModCopy {

    /**
     * Mod loaders only read files that end with .jar, so an unfinished copy is never loaded.
     */
    private static final String PREFIX = ".spawnhelm-";
    /**
     * From version 1.2.0 and earlier, when the application was called Spawnkeeper.
     */
    private static final String OLD_PREFIX = ".spawnkeeper-";
    private static final String SUFFIX = ".part";

    /**
     * What was done.
     *
     * @param skipped mods that were added to the server since the scan, or whose file name is in use there
     */
    public record Result(List<ModFile> copied, List<ModFile> skipped) {
    }

    /**
     * Copies mods to a server in the list. Fails if it runs or is busy, and reserves it meanwhile.
     */
    public static Result copy(Server server, List<ModFile> mods) throws Exception {
        Result result = server.whileStopped(() -> copy(ServerLayout.mods(server.profile().directoryPath()), mods));
        try (var _ = LogScope.of(server.profile())) {
            LOG.info("mods installed from a client: {}, skipped: {}", result.copied().size(), result.skipped().size());
        }
        return result;
    }

    /**
     * Copies mods into the folder of a new server, which nothing else uses yet. Nothing is reserved here, so other
     * packages can only use {@link #copy(Server, List)}.
     */
    static void copyToNew(Path serverDirectory, List<ModFile> mods)
            throws UserException, IOException, InterruptedException {
        copy(ServerLayout.mods(serverDirectory), mods);
    }

    private static Result copy(Path target, List<ModFile> mods)
            throws UserException, IOException, InterruptedException {
        for (ModFile mod : mods) {
            ClientScan.checkSeparate(mod.file().toAbsolutePath().getParent(), target);
            if (!Files.isRegularFile(mod.file())) {
                throw new UserException("error.mods.gone", mod.fileName());
            }
        }
        boolean created = !Files.isDirectory(target);
        if (created) {
            Files.createDirectory(target);
        }
        try {
            deleteLeftovers(target);
            List<ModFile> present = new ArrayList<>(ClientScan.read(target, Loader.UNKNOWN).mods());
            List<ModFile> copied = new ArrayList<>();
            List<ModFile> skipped = new ArrayList<>();
            for (ModFile mod : mods) {
                if (Files.exists(target.resolve(mod.fileName())) || ClientScan.onServer(mod, present).isPresent()) {
                    skipped.add(mod);
                } else {
                    copied.add(mod);
                    present.add(mod);
                }
            }
            copyAll(target, copied);
            return new Result(copied, skipped);
        } catch (Exception e) {
            if (created) {
                delete(target, e);
            }
            throw e;
        }
    }

    static void copyAll(Path target, List<ModFile> mods) throws UserException, IOException {
        Map<Path, Path> parts = new LinkedHashMap<>();
        List<Path> finished = new ArrayList<>();
        try {
            for (ModFile mod : mods) {
                Path part = target.resolve(PREFIX + parts.size() + SUFFIX);
                parts.put(part, target.resolve(mod.fileName()));
                // Gives the copy the usual permissions of a new file. Files.copy to a path would take the client's.
                try (OutputStream output = Files.newOutputStream(part)) {
                    Files.copy(mod.file(), output);
                }
            }
            for (Map.Entry<Path, Path> part : parts.entrySet()) {
                Files.move(part.getKey(), part.getValue());
                finished.add(part.getValue());
            }
        } catch (IOException | RuntimeException e) {
            finished.forEach(file -> delete(file, e));
            parts.keySet().forEach(file -> delete(file, e));
            if (e instanceof FileAlreadyExistsException) {
                throw new UserException("error.mods.exists", e.getMessage());
            }
            throw e;
        }
    }

    /**
     * Deletes parts of a copy that was cut off, for example by a power failure.
     */
    private static void deleteLeftovers(Path directory) throws IOException {
        try (
                DirectoryStream<Path> parts = Files.newDirectoryStream(
                        directory,
                        "{" + PREFIX + "," + OLD_PREFIX + "}*" + SUFFIX
                )
        ) {
            for (Path part : parts) {
                Files.deleteIfExists(part);
            }
        }
    }

    private static void delete(Path file, Exception reason) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            reason.addSuppressed(e);
        }
    }
}
