package io.github.justedlev.spawnhelm.update;

import com.sun.net.httpserver.HttpServer;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.download.Release;
import io.github.justedlev.spawnhelm.files.Checksums;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Updates an installed copy without its window. {@code packaging/test-update.sh} makes the real launcher start this
 * class instead of the application, so that the separate process, the installer, and the restart are real too.
 *
 * <p>Arguments: the file with the new version, its version, and the folder in which this class and the script wait for
 * each other.
 */
public final class InstalledUpdate {

    private InstalledUpdate() {
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        String version = args[1];
        Path work = Path.of(args[2]);
        // The script restores the settings of the launcher now, because the next start must be a normal one.
        Files.createFile(work.resolve("started"));
        while (Files.notExists(work.resolve("restored"))) {
            Thread.sleep(50);
        }
        String result = "updated";
        try {
            update(file, version);
        } catch (Throwable e) {
            result = e + ": " + e.getCause();
        }
        Path unfinished = Files.writeString(work.resolve("result.tmp"), result);
        Files.move(unfinished, work.resolve("result"));
        // The server and its threads would keep the process running.
        System.exit(0);
    }

    private static void update(Path file, String version) throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext(
                "/v" + version + "/" + file.getFileName(),
                exchange -> {
                    exchange.sendResponseHeaders(200, Files.size(file));
                    Files.copy(file, exchange.getResponseBody());
                    exchange.close();
                }
        );
        http.start();
        InstalledCopy copy = InstalledCopy.current().orElseThrow();
        Updater updater = new Updater(
                copy,
                new Downloader("Spawnhelm", Duration.ofSeconds(30)),
                URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/"),
                Path.of("/usr/bin")
        );
        Release release = new Release(version, "", List.of(new Release.File(
                copy.type().fileName(version),
                Files.size(file),
                Checksums.of(file, "SHA-256")
        )));
        PreparedUpdate update = updater.prepare(
                release,
                updater.find(release).orElseThrow(),
                share -> {
                }
        );
        update.begin();
        update.finish();
    }
}
