package io.github.justedlev.spawnhelm.download;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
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
 * Asks GitHub whether a newer version of Spawnhelm was released. It never downloads one, see {@link ReleaseDownload}.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class ReleaseCheck {

    private static final Pattern VERSION = Pattern.compile("(\\d{1,9})\\.(\\d{1,9})\\.(\\d{1,9})");
    private static final Pattern DIGEST = Pattern.compile("sha256:([0-9a-f]{64})");
    /**
     * Far more than an installer needs, so that a wrong answer cannot fill the disk.
     */
    private static final long MAX_SIZE = 1024L * 1024 * 1024;
    private static final int MAX_CHANGES = 20_000;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    /**
     * Not "releases/latest": it leaves out prereleases, and all beta versions are marked as prereleases.
     */
    private final URI releases;
    private final Duration timeLimit;

    public ReleaseCheck(DownloadSettings settings) {
        this(settings.releases(), settings.releaseCheckTimeout());
    }

    /**
     * Whether this is the version of a release, and not of a development build, whose version is null.
     */
    public static boolean isRelease(String version) {
        return version != null && VERSION.matcher(version).matches();
    }

    /**
     * Returns the newest released version if it is newer than the given one, with the changes of all versions between
     * them. Sends nothing for other builds.
     */
    public Optional<Release> newerThan(String current) throws IOException, InterruptedException {
        if (!isRelease(current)) {
            return Optional.empty();
        }
        List<Release> newer = MAPPER.readTree(get()).valueStream()
                .filter(release -> !release.path("draft").asBoolean())
                .filter(release -> release.path("tag_name").asText().startsWith("v"))
                .map(ReleaseCheck::read)
                .filter(release -> isRelease(release.version()))
                .filter(release -> isNewer(release.version(), current))
                .sorted((one, other) -> Arrays.compare(numbers(other.version()), numbers(one.version())))
                .toList();
        return newer.stream()
                .findFirst()
                .map(newest -> new Release(newest.version(), changes(newer), newest.files()));
    }

    private static Release read(JsonNode release) {
        return new Release(
                release.path("tag_name").asText().substring(1),
                ReleaseNotes.plain(release.path("body").asText("")),
                release.path("assets").valueStream()
                        // An upload that has not finished is already in the list.
                        .filter(file -> file.path("state").asText().equals("uploaded"))
                        .flatMap(file -> readFile(file).stream())
                        .toList()
        );
    }

    /**
     * Leaves out a file without a checksum, because it could not be checked after the download.
     */
    private static Optional<Release.File> readFile(JsonNode file) {
        return Optional.of(DIGEST.matcher(file.path("digest").asText()))
                .filter(Matcher::matches)
                .map(digest -> new Release.File(
                        file.path("name").asText(),
                        file.path("size").asLong(),
                        digest.group(1)
                ))
                .filter(found -> found.size() > 0 && found.size() <= MAX_SIZE);
    }

    private static String changes(List<Release> releases) {
        String text = releases.stream()
                .map(release -> (release.version() + "\n\n" + release.changes()).strip())
                .collect(Collectors.joining("\n\n"));
        return text.length() > MAX_CHANGES ? text.substring(0, MAX_CHANGES) + "..." : text;
    }

    private static boolean isNewer(String version, String other) {
        return Arrays.compare(numbers(version), numbers(other)) > 0;
    }

    private byte[] get() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(releases)
                .header("Accept", "application/vnd.github+json")
                // GitHub requires a name. The default one would also tell the Java version.
                .header("User-Agent", "Spawnhelm")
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
