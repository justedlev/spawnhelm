package io.github.justedlev.spawnhelm.download;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A local web server with fixed answers. Like Paper, it only accepts requests that name the application.
 */
public final class FakeService implements AutoCloseable {

    private final HttpServer http;
    private final Map<String, byte[]> answers = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    private final Map<String, CountDownLatch> delays = new ConcurrentHashMap<>();
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final Map<String, String> received = new ConcurrentHashMap<>();

    public FakeService() throws IOException {
        http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        http.createContext(
                "/",
                exchange -> {
                    String path = exchange.getRequestURI().getRawPath();
                    received.put(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    awaitRelease(path);
                    byte[] answer = answers.get(path);
                    if (!"spawnhelm (https://github.com/justedlev/spawnhelm)"
                            .equals(exchange.getRequestHeaders().getFirst("User-Agent"))) {
                        exchange.sendResponseHeaders(403, -1);
                    } else if (failures.containsKey(path)) {
                        exchange.sendResponseHeaders(failures.get(path), -1);
                    } else if (answer == null) {
                        exchange.sendResponseHeaders(404, -1);
                    } else {
                        exchange.sendResponseHeaders(200, answer.length);
                        exchange.getResponseBody().write(answer);
                    }
                    exchange.close();
                }
        );
        // A delayed answer must not hold up the others.
        http.setExecutor(threads);
        http.start();
    }

    public URI uri() {
        return URI.create("http://" + http.getAddress().getAddress().getHostAddress() + ":"
                + http.getAddress().getPort() + "/");
    }

    private void awaitRelease(String path) {
        CountDownLatch delay = delays.get(path);
        if (delay != null) {
            try {
                delay.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Holds back the answers for a path until the returned latch is released.
     */
    public CountDownLatch delay(String path) {
        CountDownLatch delay = new CountDownLatch(1);
        delays.put(path, delay);
        return delay;
    }

    /**
     * Answers with an error until something is served at the path.
     */
    public void fail(String path, int status) {
        failures.put(path, status);
    }

    public void serve(String path, byte[] answer) {
        failures.remove(path);
        answers.put(path, answer);
    }

    /**
     * Serves JSON with single quotes, where {@code B/} stands for the address of this server.
     */
    public void serve(String path, String json) {
        serve(path, json.replace('\'', '"').replace("B/", uri().toString()).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Returns the content that was sent to the path, or null if it was not requested.
     */
    public String received(String path) {
        return received.get(path);
    }

    public Set<String> requests() {
        return received.keySet();
    }

    @Override
    public void close() {
        http.stop(0);
        threads.shutdownNow();
    }
}
