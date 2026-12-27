package io.github.justedlev.spawnkeeper.download;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnkeeper.Configuration;
import io.vavr.control.Try;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Asks GitHub whether a newer version of Spawnkeeper was released. {@link ReleaseDownload} downloads it.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class ReleaseCheck {

    private static final Pattern VERSION = Pattern.compile("(\\d{1,9})\\.(\\d{1,9})\\.(\\d{1,9})");
    private static final Pattern SHA256 = Pattern.compile("sha256:([0-9a-fA-F]{64})");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    /**
     * Not "releases/latest": it leaves out prereleases, and all beta versions are marked as prereleases.
     */
    private final URI releases;
    private final Duration timeLimit;

    public ReleaseCheck(Configuration configuration) {
        this(configuration.releases(), configuration.releaseCheckTimeout());
    }

    /**
     * Whether this is the version of a release, and not of a development build, whose version is null.
     */
    public static boolean isRelease(String version) {
        return version != null && VERSION.matcher(version).matches();
    }

    /**
     * Returns the newest release if it is newer than the given version. Sends nothing for other builds.
     */
    public Optional<Release> newerThan(String current) throws IOException, InterruptedException {
        if (!isRelease(current)) {
            return Optional.empty();
        }
        List<JsonNode> newer = MAPPER.readTree(get()).valueStream()
                .filter(release -> !release.path("draft").asBoolean())
                .filter(release -> isRelease(version(release)))
                .filter(release -> isNewer(version(release), current))
                .sorted(Comparator.comparing(release -> numbers(version(release)), Arrays::compare))
                .toList()
                .reversed();
        // The user may skip several versions, so the changes of all of them matter.
        String changes = newer.stream()
                .map(release -> ReleaseChanges.plainText(release.path("body").asText("")))
                .filter(text -> !text.isEmpty())
                .collect(Collectors.joining("\n\n"));
        return newer.stream()
                .findFirst()
                .map(release -> new Release(version(release), changes, files(release)));
    }

    /**
     * Returns the version of a release, or a text that is not a version.
     */
    private static String version(JsonNode release) {
        String tag = release.path("tag_name").asText();
        return tag.startsWith("v") ? tag.substring(1) : "";
    }

    /**
     * Leaves out files that are still being uploaded, and those that could not be checked after the download.
     */
    private static List<Release.File> files(JsonNode release) {
        return release.path("assets").valueStream()
                .filter(file -> file.path("state").asText().equals("uploaded"))
                .flatMap(file -> file(file).stream())
                .toList();
    }

    private static Optional<Release.File> file(JsonNode file) {
        return Optional.of(SHA256.matcher(file.path("digest").asText()))
                .filter(Matcher::matches)
                .map(matcher -> matcher.group(1))
                .flatMap(sha256 -> address(file.path("browser_download_url").asText())
                        .map(uri -> new Release.File(
                                file.path("name").asText(), uri, file.path("size").asLong(), sha256
                        )));
    }

    private static Optional<URI> address(String text) {
        return Try.of(() -> URI.create(text))
                .map(uri -> Optional.of(uri).filter(address -> address.getHost() != null))
                .recover(IllegalArgumentException.class, e -> Optional.empty())
                .get();
    }

    private static boolean isNewer(String version, String other) {
        return Arrays.compare(numbers(version), numbers(other)) > 0;
    }

    private byte[] get() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(releases)
                .header("Accept", "application/vnd.github+json")
                // GitHub requires a name. The default one would also tell the Java version.
                .header("User-Agent", "Spawnkeeper")
                .build();
        CompletableFuture<HttpResponse<byte[]>> answer =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            // The time limit of a request ends with the headers, so it would not stop a stalled answer.
            HttpResponse<byte[]> response = answer.get(timeLimit.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + ": " + releases);
            }
            return response.body();
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("No answer in time: " + releases, e);
        } finally {
            answer.cancel(true);
        }
    }

    private static int[] numbers(String version) {
        Matcher matcher = VERSION.matcher(version);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(version);
        }
        return new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3))};
    }
}
