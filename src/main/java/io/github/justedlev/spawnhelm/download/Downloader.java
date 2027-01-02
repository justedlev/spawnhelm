package io.github.justedlev.spawnhelm.download;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.Checksums;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.DoubleConsumer;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;

/**
 * Requests to the services that provide servers and mods. A request fails when no data arrives for some time.
 */
@RequiredArgsConstructor
public final class Downloader {

    /**
     * Paper rejects requests that do not name the application and a way to contact its authors.
     */
    private static final String USER_AGENT = "spawnhelm (https://github.com/justedlev/spawnhelm)";

    private static final int MAX_ANSWER = 32 * 1024 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private static final int MAX_REDIRECTS = 5;
    private static final HttpClient CLIENT = client(HttpClient.Redirect.NORMAL);
    private static final HttpClient WITHOUT_REDIRECTS = client(HttpClient.Redirect.NEVER);

    /**
     * Decides about each address, also those of redirects. The HTTP client itself would send a key to any of them.
     */
    @FunctionalInterface
    public interface Access {

        /**
         * Returns the headers for this address.
         *
         * @throws IOException if the address must not be opened
         */
        Map<String, String> headers(URI uri) throws IOException, UserException;
    }

    /**
     * Decides whether a downloaded file is complete and is the expected one.
     */
    interface Check {
        boolean passes(Path file) throws IOException;
    }

    /**
     * Receives a file in parts. An exception stops the transfer.
     */
    public interface Receiver {
        void accept(byte[] part) throws IOException, UserException;
    }

    /**
     * The service has answered with an error.
     */
    @Getter
    public static final class StatusException extends IOException {

        private final int status;
        private final URI uri;
        /**
         * Where the service redirects to, or null.
         */
        private final String location;

        private StatusException(int status, URI uri, String location) {
            super("HTTP " + status + ": " + uri);
            this.status = status;
            this.uri = uri;
            this.location = location;
        }
    }

    private final String userAgent;
    /**
     * How long to wait for more data. The total time of a download is not limited.
     */
    private final Duration stallTimeout;
    /**
     * Null if all addresses are allowed and need no more headers.
     */
    private final Access access;

    Downloader(Duration stallTimeout) {
        this(USER_AGENT, stallTimeout);
    }

    public Downloader(String userAgent, Duration stallTimeout) {
        this(userAgent, stallTimeout, null);
    }

    private static HttpClient client(HttpClient.Redirect redirects) {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(redirects).build();
    }

    public JsonNode json(URI uri) throws IOException, InterruptedException, UserException {
        return json(HttpRequest.newBuilder(uri));
    }

    public JsonNode post(URI uri, JsonNode content) throws IOException, InterruptedException, UserException {
        return json(HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(content.toString())));
    }

    /**
     * Downloads a server to {@code server.jar} in the given directory. The file appears there only if it passes the
     * check.
     *
     * @param size expected size for the progress, or 0 to use the size that the service announces with the file
     */
    Path server(URI uri, Path directory, long size, Check check, DoubleConsumer progress)
            throws IOException, InterruptedException, UserException {
        Files.createDirectories(directory);
        Path target = directory.resolve("server.jar");
        file(uri, target, size, check, progress);
        return target;
    }

    /**
     * Downloads a file, which appears only if it passes the check. The parameters are the same as for a server.
     */
    void file(URI uri, Path target, long size, Check check, DoubleConsumer progress)
            throws IOException, InterruptedException, UserException {
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            fetch(uri, temporary, size, progress);
            if (!check.passes(temporary)) {
                throw new UserException("error.download.checksum");
            }
            Files.move(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static Check checksum(String algorithm, String expected) {
        return file -> Checksums.of(file, algorithm).equalsIgnoreCase(expected);
    }

    /**
     * Encodes one part of a path, such as a version that contains spaces.
     */
    static String encode(String part) {
        return URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private void fetch(URI uri, Path target, long size, DoubleConsumer progress)
            throws IOException, InterruptedException, UserException {
        try (OutputStream output = Files.newOutputStream(target); Body body = open(HttpRequest.newBuilder(uri))) {
            long expected = size > 0 ? size : body.size;
            long received = 0;
            byte[] part;
            while ((part = body.next()) != null) {
                output.write(part);
                received += part.length;
                if (expected > 0) {
                    progress.accept(Math.min(1.0, (double) received / expected));
                }
            }
        }
    }

    public void fetch(URI uri, Receiver receiver) throws IOException, InterruptedException, UserException {
        fetch(HttpRequest.newBuilder(uri), receiver);
    }

    private void fetch(HttpRequest.Builder request, Receiver receiver)
            throws IOException, InterruptedException, UserException {
        try (Body body = open(request)) {
            byte[] part;
            while ((part = body.next()) != null) {
                receiver.accept(part);
            }
        }
    }

    private JsonNode json(HttpRequest.Builder request) throws IOException, InterruptedException, UserException {
        return MAPPER.readTree(content(request));
    }

    /**
     * Reads a short answer that is not JSON.
     */
    byte[] content(URI uri) throws IOException, InterruptedException, UserException {
        return content(HttpRequest.newBuilder(uri));
    }

    private byte[] content(HttpRequest.Builder request) throws IOException, InterruptedException, UserException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        fetch(
                request,
                part -> {
                    if (content.size() + part.length > MAX_ANSWER) {
                        throw new IOException("The answer is too long");
                    }
                    content.write(part);
                }
        );
        return content.toByteArray();
    }

    private Body open(HttpRequest.Builder builder) throws IOException, InterruptedException, UserException {
        if (access == null) {
            return open(CLIENT, builder);
        }
        HttpRequest.Builder next = builder;
        for (int i = 0; i < MAX_REDIRECTS; i++) {
            HttpRequest request = next.build();
            access.headers(request.uri()).forEach(next::setHeader);
            try {
                return open(WITHOUT_REDIRECTS, next);
            } catch (StatusException e) {
                if (!REDIRECTS.contains(e.status) || e.location == null || !request.method().equals("GET")) {
                    throw e;
                }
                next = HttpRequest.newBuilder(target(request.uri(), e.location));
            }
        }
        throw new IOException("Too many redirects");
    }

    private static URI target(URI uri, String location) throws IOException {
        try {
            return uri.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid redirect", e);
        }
    }

    private Body open(HttpClient client, HttpRequest.Builder builder)
            throws IOException, InterruptedException, UserException {
        HttpRequest httpRequest = builder.header("User-Agent", userAgent).build();
        // HttpRequest.timeout is not used, because since Java 26 it limits the total time of the download.
        CompletableFuture<HttpResponse<Flow.Publisher<List<ByteBuffer>>>> request = client.sendAsync(
                httpRequest,
                HttpResponse.BodyHandlers.ofPublisher()
        );
        HttpResponse<Flow.Publisher<List<ByteBuffer>>> response;
        try {
            response = request.get(stallTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw failure("error.download.timeout", e);
        } catch (ExecutionException e) {
            throw networkFailure(e.getCause());
        } finally {
            // Has no effect on a request that has been answered.
            request.cancel(true);
        }
        Body body = new Body(stallTimeout, response.headers().firstValueAsLong("Content-Length").orElse(0));
        response.body().subscribe(body);
        if (response.statusCode() != 200) {
            body.close();
            throw new StatusException(
                    response.statusCode(),
                    httpRequest.uri(),
                    response.headers().firstValue("Location").orElse(null)
            );
        }
        return body;
    }

    /**
     * Returns the exception to throw for an error of the HTTP client.
     */
    private static UserException networkFailure(Throwable error) throws IOException {
        if (error instanceof HttpTimeoutException) {
            return failure("error.download.timeout", error);
        }
        // A rejected certificate is not a connection problem, so checking the connection would not help.
        if (error instanceof IOException && (!(error instanceof SSLException) || lostInHandshake(error))) {
            return failure("error.download.connection", error);
        }
        throw error instanceof IOException io ? io : new IOException(error);
    }

    /**
     * Whether the connection was lost during the TLS handshake. Java reports this with the same type as a rejected
     * certificate, but the cause is an error of the connection. If the service closes the connection normally, there is
     * no cause, as for a handshake that it refuses. Only the message of the HTTP client tells these two apart. If a new
     * version of Java changes it, the original error is shown, and {@code DownloaderTest} fails.
     */
    private static boolean lostInHandshake(Throwable error) {
        if (!(error instanceof SSLHandshakeException)) {
            return false;
        }
        Throwable cause = error.getCause();
        if (cause == null) {
            return "Remote host terminated the handshake".equals(error.getMessage());
        }
        return cause instanceof IOException && !(cause instanceof SSLException);
    }

    private static UserException failure(String key, Throwable cause) {
        UserException failure = new UserException(key);
        failure.initCause(cause);
        return failure;
    }

    /**
     * The content of a response, read by one thread. The stream of the HTTP client is not used, because it has no time
     * limit for a single read.
     */
    @RequiredArgsConstructor
    private static final class Body implements Flow.Subscriber<List<ByteBuffer>>, AutoCloseable {

        /**
         * Without data, this is the end of the content or, with an error, a failure.
         */
        private record Event(byte[] data, Throwable error) {
        }

        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final Duration stallTimeout;
        /**
         * Announced size of the content, or 0 if unknown.
         */
        private final long size;
        private Flow.Subscription subscription;
        private boolean closed;

        /**
         * Returns the next part of the content, or null at the end.
         */
        byte[] next() throws IOException, InterruptedException, UserException {
            Event event = events.poll(stallTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (event == null) {
                throw new UserException("error.download.timeout");
            }
            if (event.error() != null) {
                throw networkFailure(event.error());
            }
            if (event.data() != null) {
                // One part at a time, so a slow disk does not fill the memory.
                request();
            }
            return event.data();
        }

        private synchronized void request() {
            subscription.request(1);
        }

        @Override
        public synchronized void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (closed) {
                subscription.cancel();
            } else {
                subscription.request(1);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            ByteBuffer data = ByteBuffer.allocate(buffers.stream().mapToInt(ByteBuffer::remaining).sum());
            buffers.forEach(data::put);
            events.add(new Event(data.array(), null));
        }

        @Override
        public void onError(Throwable error) {
            events.add(new Event(null, error));
        }

        @Override
        public void onComplete() {
            events.add(new Event(null, null));
        }

        /**
         * Stops the transfer if it has not finished.
         */
        @Override
        public synchronized void close() {
            closed = true;
            if (subscription != null) {
                subscription.cancel();
            }
        }
    }
}
