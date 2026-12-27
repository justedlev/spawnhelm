package io.github.justedlev.spawnkeeper.ui;

import com.sun.net.httpserver.HttpServer;
import io.github.justedlev.spawnkeeper.Configuration;
import io.github.justedlev.spawnkeeper.SpawnkeeperApplication;
import io.github.justedlev.spawnkeeper.download.ReleaseCheck;
import io.github.justedlev.spawnkeeper.download.ReleaseDownload;
import io.github.justedlev.spawnkeeper.update.AppUpdater;
import io.github.justedlev.spawnkeeper.update.PackageType;
import lombok.RequiredArgsConstructor;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The application as version 1.2.0 from the Windows installer, with a local web server that offers version 1.3.0.
 */
@RequiredArgsConstructor
final class UpdatableApplication extends SpawnkeeperApplication {

    /**
     * Imitates the releases on GitHub.
     */
    static final class Releases implements AutoCloseable {

        private final HttpServer http;
        private final List<String> requests = new CopyOnWriteArrayList<>();

        Releases(boolean complete, String file) throws Exception {
            http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            byte[] content = file.getBytes(StandardCharsets.UTF_8);
            String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
            String asset = "{'name':'Spawnkeeper-1.3.0.exe','state':'uploaded','size':" + content.length
                    + ",'digest':'sha256:" + sha256 + "','browser_download_url':'" + uri("/file") + "'}";
            serve("/file", content);
            serve(
                    "/releases", ("[{'tag_name':'v1.3.0','body':'### Features\\n\\n* a new button','assets':["
                            + (complete ? asset : "") + "]}]").replace('\'', '"').getBytes(StandardCharsets.UTF_8)
            );
            http.start();
        }

        private void serve(String path, byte[] answer) {
            http.createContext(
                    path, exchange -> {
                        requests.add(path);
                        exchange.sendResponseHeaders(200, answer.length);
                        exchange.getResponseBody().write(answer);
                        exchange.close();
                    }
            );
        }

        private URI uri(String path) {
            return URI.create("http://" + http.getAddress().getAddress().getHostAddress() + ":"
                    + http.getAddress().getPort() + path);
        }

        List<String> requests() {
            return List.copyOf(requests);
        }

        @Override
        public void close() {
            http.stop(0);
        }
    }

    private final Releases releases;
    private final Path launcher;
    private final AppUpdater.Starter starter;

    @Override
    protected ReleaseNotice createReleaseNotice(
            Configuration configuration, Background background, boolean enabled, Consumer<Boolean> save
    ) {
        Configuration local = new Configuration(
                configuration.mojang(), configuration.paper(), configuration.purpur(), configuration.fabric(),
                configuration.quilt(), configuration.forge(), configuration.forgePromotions(),
                configuration.neoForge(), configuration.modrinth(), releases.uri("/releases"),
                configuration.stallTimeout(), configuration.releaseCheckTimeout(), configuration.saveTimeout(),
                configuration.backupRetryDelay(), configuration.automaticRestarts(), configuration.stableUptime(),
                configuration.consoleLines(), configuration.usageInterval(), configuration.folderTimeout(),
                configuration.logFileName(), configuration.logFileSize(), configuration.logHistory(),
                configuration.logTotalSize(), configuration.logLevel()
        );
        return new ReleaseNotice(
                new ReleaseCheck(local),
                new AppUpdater(PackageType.EXE, launcher, new ReleaseDownload(Duration.ofSeconds(10)), starter),
                "1.2.0", background, enabled, save
        );
    }
}
