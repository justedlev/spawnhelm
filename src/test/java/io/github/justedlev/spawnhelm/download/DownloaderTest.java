package io.github.justedlev.spawnhelm.download;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.files.LocalSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ServerSocketFactory;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a download must do on a bad connection, whatever HTTP client it uses. See
 * {@code docs/decisions/0001-http-transport.md}.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DownloaderTest {

    private static final byte[] CONTENT = "content of a file".getBytes(StandardCharsets.UTF_8);
    /**
     * Only for downloads that must stop. A longer pause of the computer does not change their result.
     */
    private static final Duration SHORT = Duration.ofMillis(500);
    private static final Duration LONG = Duration.ofSeconds(30);

    /**
     * Where a server stops to answer.
     */
    private enum Stall {
        TLS_HANDSHAKE, HEADERS, BODY
    }

    /**
     * How a connection ends during the TLS handshake.
     */
    private enum Loss {
        CLOSED, RESET, INCOMPLETE_RECORD
    }

    @TempDir
    Path directory;

    private SocketService service;

    @BeforeEach
    void setUp() throws IOException {
        service = new SocketService();
    }

    @AfterEach
    void tearDown() throws IOException {
        service.close();
    }

    private void serve(String path, String... headers) {
        service.serve(
                path,
                connection -> {
                    connection.head(200, headers);
                    connection.body(CONTENT);
                }
        );
    }

    private static String length(long length) {
        return "Content-Length: " + length;
    }

    private void download(Duration stallTimeout, URI uri, long size, List<Double> progress) throws Exception {
        new Downloader(stallTimeout).file(uri, directory.resolve("file"), size, file -> true, progress::add);
    }

    private void download(Duration stallTimeout, URI uri) throws Exception {
        download(stallTimeout, uri, 0, new ArrayList<>());
    }

    private static void assertFails(String key, Executable action) {
        assertEquals(key, assertThrows(UserException.class, action).key());
    }

    private void assertFiles(String... names) throws IOException {
        try (var files = Files.list(directory)) {
            assertEquals(List.of(names), files.map(file -> file.getFileName().toString()).toList());
        }
    }

    @Test
    void checksTemporaryFileBeforePublication() throws Exception {
        try (FakeService catalog = new FakeService()) {
            catalog.serve("/file", CONTENT);
            Path target = directory.resolve("file");
            Downloader downloader = new Downloader(LONG);
            Downloader.Check wrong = Downloader.checksum("SHA-256", "0".repeat(64));
            assertFails("error.download.checksum", () -> downloader.file(
                    catalog.uri().resolve("file"),
                    target,
                    0,
                    temporary -> {
                        assertEquals(directory.resolve("file.tmp"), temporary);
                        assertTrue(Files.notExists(target));
                        assertArrayEquals(CONTENT, Files.readAllBytes(temporary));
                        return wrong.passes(temporary);
                    },
                    progress -> {
                    }
            ));
            assertFiles();
        }
    }

    @Test
    void downloadsFile() throws Exception {
        service.serve(
                "/file",
                connection -> {
                    connection.head(200, length(3L * CONTENT.length));
                    for (int part = 0; part < 3; part++) {
                        connection.body(CONTENT);
                    }
                }
        );
        List<Double> progress = new ArrayList<>();
        download(LONG, service.uri("/file"), 0, progress);
        assertEquals(
                new String(CONTENT, StandardCharsets.UTF_8).repeat(3),
                Files.readString(directory.resolve("file"))
        );
        assertFiles("file");
        assertEquals(progress.stream().sorted().toList(), progress);
        assertEquals(1.0, progress.getLast());
    }

    /**
     * Without a size in the answer, only the caller can know it.
     */
    @Test
    void showsProgressOnlyWithKnownSize() throws Exception {
        serve("/file");
        List<Double> progress = new ArrayList<>();
        download(LONG, service.uri("/file"), 0, progress);
        assertEquals(List.of(), progress);
        Files.delete(directory.resolve("file"));
        download(LONG, service.uri("/file"), 2L * CONTENT.length, progress);
        assertEquals(0.5, progress.getLast());
    }

    /**
     * The timeout is for every wait, not for the whole download.
     */
    @Test
    void allowsSlowDownload() throws Exception {
        Duration stallTimeout = Duration.ofSeconds(2);
        service.serve(
                "/file",
                connection -> {
                    connection.head(200, length(10L * CONTENT.length));
                    for (int part = 0; part < 10; part++) {
                        connection.body(CONTENT);
                        Thread.sleep(250);
                    }
                }
        );
        long start = System.nanoTime();
        download(stallTimeout, service.uri("/file"));
        assertTrue(System.nanoTime() - start > stallTimeout.toNanos());
        assertEquals(10L * CONTENT.length, Files.size(directory.resolve("file")));
    }

    /**
     * Returns the address of a file whose download never ends.
     */
    private URI stalled(Stall stall) {
        service.serve(
                "/file",
                connection -> {
                    if (stall == Stall.BODY) {
                        connection.head(200, length(1000));
                        connection.body(CONTENT);
                    }
                    connection.stall();
                }
        );
        return service.uri(stall == Stall.TLS_HANDSHAKE ? "https" : "http", "/file");
    }

    @ParameterizedTest
    @EnumSource
    void stopsStalledDownload(Stall stall) throws Exception {
        URI uri = stalled(stall);
        assertFails("error.download.timeout", () -> download(SHORT, uri));
        assertTrue(service.awaitDrop());
        assertFiles();
    }

    /**
     * The interface cancels its work in the same way.
     */
    @ParameterizedTest
    @EnumSource
    void stopsWhenInterrupted(Stall stall) throws Exception {
        URI uri = stalled(stall);
        CountDownLatch received = new CountDownLatch(stall == Stall.BODY ? 1 : 0);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Executable download = () -> new Downloader(LONG).file(
                uri,
                directory.resolve("file"),
                0,
                file -> true,
                progress -> received.countDown()
        );
        Thread thread = Thread.ofPlatform().start(() -> error.set(assertThrows(Exception.class, download)));
        assertTrue(service.awaitStall());
        // An interrupt while the data is written could end the download with another exception.
        assertTrue(received.await(10, TimeUnit.SECONDS));
        thread.interrupt();
        assertTrue(thread.join(Duration.ofSeconds(10)));
        assertInstanceOf(InterruptedException.class, error.get());
        assertTrue(service.awaitDrop());
        assertFiles();
    }

    @Test
    void reportsRefusedConnection() throws Exception {
        URI uri;
        try (ServerSocket closed = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            uri = URI.create("http://" + closed.getInetAddress().getHostAddress() + ":" + closed.getLocalPort() + "/");
        }
        assertFails("error.download.connection", () -> download(LONG, uri));
        assertFiles();
    }

    @Test
    void reportsConnectionClosedWithoutAnswer() throws Exception {
        service.serve(
                "/file",
                connection -> {
                }
        );
        assertFails("error.download.connection", () -> download(LONG, service.uri("/file")));
        assertFiles();
    }

    /**
     * Not all services provide a checksum, so an incomplete file must never look complete.
     */
    @ParameterizedTest
    @ValueSource(strings = {"Content-Length: 1000", "Transfer-Encoding: chunked"})
    void reportsIncompleteFile(String header) throws Exception {
        service.serve(
                "/file",
                connection -> {
                    connection.head(200, header);
                    // One complete chunk, without the empty one that marks the end
                    connection.body("5\r\nabcde\r\n".getBytes(StandardCharsets.UTF_8));
                }
        );
        assertFails("error.download.connection", () -> download(LONG, service.uri("/file")));
        assertFiles();
    }

    /**
     * A service that limits its requests must not get the same one again at once.
     */
    @ParameterizedTest
    @ValueSource(ints = {404, 429, 503})
    void reportsStatusWithoutRetry(int status) throws Exception {
        service.serve(
                "/file",
                connection -> {
                    connection.head(status, "Retry-After: 0", length(CONTENT.length));
                    connection.body(CONTENT);
                }
        );
        URI uri = service.uri("/file");
        var error = assertThrows(Downloader.StatusException.class, () -> download(LONG, uri));
        assertEquals(status, error.status());
        assertEquals(uri, error.uri());
        assertEquals(List.of("/file"), service.requests);
        assertFiles();
    }

    @Test
    void followsRedirect() throws Exception {
        service.serve("/old", connection -> connection.head(302, "Location: /new", length(0)));
        serve("/new", length(CONTENT.length));
        assertArrayEquals(CONTENT, new Downloader(LONG).content(service.uri("/old")));
        assertEquals(List.of("/old", "/new"), service.requests);
    }

    @Test
    void stopsEndlessRedirects() {
        service.serve("/file", connection -> connection.head(302, "Location: /file", length(0)));
        URI uri = service.uri("/file");
        var error = assertThrows(Downloader.StatusException.class, () -> new Downloader(LONG).content(uri));
        assertEquals(302, error.status());
    }

    /**
     * Starts a server that reads the first message of a TLS client, sends the answer, and ends the connection.
     */
    private static ServerSocket handshakeServer(byte[] answer, boolean reset) throws IOException {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(new FutureTask<>(() -> {
            // The HTTP client can connect a second time. Closing the server ends this.
            while (true) {
                try (Socket socket = server.accept()) {
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    // The type and the version. Unread data would reset the connection.
                    input.skipNBytes(3);
                    input.skipNBytes(input.readUnsignedShort());
                    socket.getOutputStream().write(answer);
                    socket.setSoLinger(reset, 0);
                }
            }
        }));
        return server;
    }

    private static URI secureUri(ServerSocket server) {
        return URI.create("https://127.0.0.1:" + server.getLocalPort() + "/file");
    }

    /**
     * For example, by a firewall. Java reports it with the same type of exception as a rejected certificate.
     */
    @ParameterizedTest
    @EnumSource
    void reportsConnectionLostInTlsHandshake(Loss loss) throws Exception {
        // The beginning of a handshake message of 100 bytes
        byte[] answer = loss == Loss.INCOMPLETE_RECORD ? new byte[]{22, 3, 3, 0, 100, 2, 0} : new byte[0];
        try (ServerSocket server = handshakeServer(answer, loss == Loss.RESET)) {
            assertFails("error.download.connection", () -> download(LONG, secureUri(server)));
        }
        assertFiles();
    }

    /**
     * A service that refuses the handshake has answered, so the connection works.
     */
    @Test
    void keepsErrorOfRefusedTlsHandshake() throws Exception {
        // The fatal alert "handshake_failure"
        try (ServerSocket server = handshakeServer(new byte[]{21, 3, 3, 0, 2, 2, 40}, false)) {
            var error = assertThrows(SSLException.class, () -> download(LONG, secureUri(server)));
            assertTrue(error.getMessage().contains("handshake_failure"), error::getMessage);
        }
        assertFiles();
    }

    @Test
    void keepsErrorOfServiceWithoutTls() throws Exception {
        byte[] answer = "HTTP/1.1 400 Bad Request\r\n\r\n".getBytes(StandardCharsets.UTF_8);
        try (ServerSocket server = handshakeServer(answer, false)) {
            assertThrows(SSLException.class, () -> download(LONG, secureUri(server)));
        }
        assertFiles();
    }

    /**
     * This is not a connection problem, so the message must not tell the user to check the connection.
     */
    @Test
    void rejectsUntrustedCertificate(@TempDir Path certificates) throws Exception {
        try (SocketService untrusted = new SocketService(certificate(certificates.resolve("keys.p12")))) {
            untrusted.serve("/file", connection -> connection.head(200, length(0)));
            assertCertificateRejected(() -> download(LONG, untrusted.uri("https", "/file")));
            assertEquals(List.of(), untrusted.requests);
        }
        assertFiles();
    }

    @Test
    void refusesRedirectFromHttpsToHttp(@TempDir Path certificates) throws Exception {
        Path store = certificates.resolve("keys.p12");
        serve("/plain", length(CONTENT.length));
        try (SocketService secure = new SocketService(certificate(store))) {
            secure.serve("/link", connection -> connection.head(302, "Location: " + service.uri("/plain"), length(0)));
            runTrusting(store, RedirectCheck.class, secure.uri("https", "/link"));
            assertEquals(List.of("/link"), secure.requests);
            assertTrue(service.requests.isEmpty());
        }
    }

    /**
     * The certificate is trusted, but only for the address and not for the name.
     */
    @Test
    void rejectsCertificateOfOtherHost(@TempDir Path certificates) throws Exception {
        Path store = certificates.resolve("keys.p12");
        try (SocketService secure = new SocketService(certificate(store))) {
            secure.serve("/file", connection -> connection.head(200, length(0)));
            int port = secure.uri("/file").getPort();
            runTrusting(store, HostCheck.class, URI.create("https://localhost:" + port + "/file"));
            assertEquals(List.of(), secure.requests);
        }
    }

    private static void assertCertificateRejected(Executable action) {
        Throwable error = assertThrows(SSLException.class, action);
        while (error != null && !(error instanceof CertificateException)) {
            error = error.getCause();
        }
        assertInstanceOf(CertificateException.class, error);
    }

    /**
     * Runs a check in another JVM, the only one that trusts the temporary certificate. The shared client in the tests
     * keeps its normal trust.
     */
    private static void runTrusting(Path store, Class<?> check, URI uri) throws Exception {
        Process child = new ProcessBuilder(
                LocalSystem.defaultJava(),
                "-Djavax.net.ssl.trustStore=" + store,
                "-Djavax.net.ssl.trustStorePassword=password",
                "-cp",
                System.getProperty("java.class.path"),
                check.getName(),
                uri.toString()
        ).inheritIO().start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
        } finally {
            child.destroyForcibly().waitFor();
        }
    }

    public static class HostCheck {
        public static void main(String[] args) {
            assertCertificateRejected(() -> new Downloader(LONG).content(URI.create(args[0])));
        }
    }

    public static class RedirectCheck {
        public static void main(String[] args) {
            var error = assertThrows(
                    Downloader.StatusException.class,
                    () -> new Downloader(LONG).content(URI.create(args[0]))
            );
            assertEquals(302, error.status());
        }
    }

    private static ServerSocketFactory certificate(Path file) throws Exception {
        char[] password = "password".toCharArray();
        Process keytool = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "test",
                "-keyalg",
                "EC",
                "-dname",
                "CN=127.0.0.1",
                "-ext",
                "san=ip:127.0.0.1",
                "-storetype",
                "PKCS12",
                "-keystore",
                file.toString(),
                "-storepass",
                new String(password)
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(keytool.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, keytool.exitValue());
        } finally {
            keytool.destroyForcibly().waitFor();
        }
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(file)) {
            keys.load(input, password);
        }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, null);
        return context.getServerSocketFactory();
    }

    /**
     * Sends the same part until the client closes the connection.
     */
    private void serveEndlessFile() {
        service.serve(
                "/file",
                connection -> {
                    connection.head(200);
                    byte[] part = new byte[1024 * 1024];
                    while (true) {
                        connection.body(part);
                    }
                }
        );
    }

    @Test
    void stopsTooLongAnswer() throws Exception {
        serveEndlessFile();
        var error = assertThrows(IOException.class, () -> new Downloader(LONG).content(service.uri("/file")));
        assertEquals("The answer is too long", error.getMessage());
        assertTrue(service.awaitDrop());
    }

    /**
     * For example, if the disk is full.
     */
    @Test
    void stopsWhenReceiverFails() throws Exception {
        serveEndlessFile();
        IOException failure = new IOException("full");
        assertSame(
                failure,
                assertThrows(
                        IOException.class,
                        () -> new Downloader(LONG).fetch(
                                service.uri("/file"),
                                part -> {
                                    throw failure;
                                }
                        )
                )
        );
        assertTrue(service.awaitDrop());
    }

    /**
     * If the disk is slower than the connection, the server has to wait. Otherwise the file would fill the memory.
     */
    @Test
    void slowsServerDownForSlowReceiver() throws Exception {
        int parts = 64;
        byte[] part = new byte[1024 * 1024];
        service.serve(
                "/file",
                connection -> {
                    connection.head(200, length((long) parts * part.length));
                    for (int i = 0; i < parts; i++) {
                        connection.body(part);
                    }
                }
        );
        AtomicLong received = new AtomicLong();
        AtomicLong ahead = new AtomicLong();
        new Downloader(LONG).fetch(
                service.uri("/file"),
                data -> {
                    if (received.getAndAdd(data.length) == 0) {
                        ahead.set(sentWhileWaiting());
                    }
                }
        );
        assertEquals((long) parts * part.length, received.get());
        // The rest is in the buffers of the system, which are smaller than this.
        assertTrue(ahead.get() < received.get() / 2, () -> ahead + " bytes were sent");
    }

    /**
     * Returns how much the server has sent when it cannot send more.
     */
    private long sentWhileWaiting() {
        long before;
        do {
            before = service.sent.get();
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        } while (service.sent.get() > before);
        return before;
    }
}
