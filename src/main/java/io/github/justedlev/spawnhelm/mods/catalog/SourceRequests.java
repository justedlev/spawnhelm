package io.github.justedlev.spawnhelm.mods.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.download.Downloader;
import io.github.justedlev.spawnhelm.files.Checksums;
import io.github.justedlev.spawnhelm.model.ModSource;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;

/**
 * Requests to one source, with errors that the user can understand.
 */
@RequiredArgsConstructor
final class SourceRequests {

    /**
     * Modrinth requires a name that identifies the application. It must not say anything about the user.
     */
    static final String USER_AGENT = "Spawnhelm";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * Keeps requests with many ids short enough.
     */
    private static final int BATCH = 100;

    private final ModSource source;
    private final URI api;
    private final Downloader downloader;

    private interface Request<T> {
        T send() throws IOException, InterruptedException, UserException;
    }

    JsonNode get(String path, Map<String, String> parameters) throws IOException, InterruptedException, UserException {
        String query = parameters.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return send(() -> downloader.json(api.resolve(path + "?" + query)));
    }

    JsonNode post(String path, Map<String, Object> content) throws IOException, InterruptedException, UserException {
        return send(() -> downloader.post(api.resolve(path), MAPPER.valueToTree(content)));
    }

    /**
     * Downloads a file and verifies its checksum. The target is deleted if this fails.
     */
    void download(ModVersion.File file, Path target, LongConsumer onReceived)
            throws IOException, InterruptedException, UserException {
        MessageDigest digest = Checksums.digest(file.algorithm());
        boolean complete = false;
        AtomicLong received = new AtomicLong();
        try (OutputStream output = Files.newOutputStream(target)) {
            send(() -> {
                downloader.fetch(
                        file.uri(),
                        part -> {
                            if (received.addAndGet(part.length) > file.size()) {
                                throw new UserException("error.download.checksum");
                            }
                            output.write(part);
                            digest.update(part);
                            onReceived.accept(part.length);
                        }
                );
                return null;
            });
            if (!Checksums.finish(digest).equals(file.checksum())) {
                throw new UserException("error.download.checksum");
            }
            complete = true;
        } finally {
            if (!complete) {
                Files.deleteIfExists(target);
            }
        }
    }

    /**
     * Only the host is named, because the address can contain many ids.
     */
    private <T> T send(Request<T> request) throws IOException, InterruptedException, UserException {
        try {
            return request.send();
        } catch (Downloader.StatusException e) {
            if (e.status() == 429) {
                throw new UserException("error.catalog.limit", source.title());
            }
            if (source.keyNeeded() && (e.status() == 401 || e.status() == 403)) {
                throw new UserException("error.catalog.key-refused");
            }
            throw new IOException("HTTP " + e.status() + ": " + e.uri().getHost());
        }
    }

    static <T> List<List<T>> batches(List<T> values) {
        List<List<T>> batches = new ArrayList<>();
        for (int i = 0; i < values.size(); i += BATCH) {
            batches.add(values.subList(i, Math.min(i + BATCH, values.size())));
        }
        return batches;
    }

    /**
     * Titles are shown in one line, so line breaks could imitate other texts of the interface.
     */
    static String line(JsonNode node) {
        return node.asText("").replaceAll("[\\p{Cntrl}\\u2028\\u2029\\u202A-\\u202E\\u2066-\\u2069]+", " ").trim();
    }
}
