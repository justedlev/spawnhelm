package io.github.justedlev.spawnhelm.download;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ServerSocketFactory;

/**
 * A local web server whose answers can be slow or incomplete, or stop at any place. {@link FakeService} is simpler for
 * complete answers.
 */
final class SocketService implements AutoCloseable {

    /**
     * Writes an answer. The connection is closed at the end.
     */
    interface Answer {
        void send(Connection connection) throws IOException, InterruptedException;
    }

    /**
     * Paths of the requests in their order.
     */
    final List<String> requests = new CopyOnWriteArrayList<>();
    /**
     * How much of the answers the system has accepted, also if the client has not read it yet.
     */
    final AtomicLong sent = new AtomicLong();
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final Semaphore waiting = new Semaphore(0);
    private final Semaphore dropped = new Semaphore(0);
    private final ServerSocket server;
    private volatile boolean closed;

    SocketService() throws IOException {
        this(ServerSocketFactory.getDefault());
    }

    SocketService(ServerSocketFactory factory) throws IOException {
        server = factory.createServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(this::accept);
    }

    URI uri(String scheme, String path) {
        return URI.create(scheme + "://" + server.getInetAddress().getHostAddress() + ":"
                + server.getLocalPort() + path);
    }

    URI uri(String path) {
        return uri("http", path);
    }

    void serve(String path, Answer answer) {
        answers.put(path, answer);
    }

    /**
     * Waits until a connection has stopped in {@link Connection#stall} or before its request.
     */
    boolean awaitStall() throws InterruptedException {
        return waiting.tryAcquire(10, TimeUnit.SECONDS);
    }

    /**
     * Waits until the client has closed a connection before its answer was complete.
     */
    boolean awaitDrop() throws InterruptedException {
        return dropped.tryAcquire(10, TimeUnit.SECONDS);
    }

    private void accept() {
        while (!closed) {
            try {
                Socket socket = server.accept();
                sockets.add(socket);
                if (closed) {
                    socket.close();
                    return;
                }
                Thread.ofVirtual().start(() -> answer(socket));
            } catch (IOException e) {
                // The server is closed, or a client has rejected the certificate.
            }
        }
    }

    private void answer(Socket socket) {
        try (socket) {
            Connection connection = new Connection(socket);
            String path = connection.request();
            requests.add(path);
            Answer answer = answers.get(path);
            if (answer == null) {
                connection.head(404, "Content-Length: 0");
            } else {
                answer.send(connection);
            }
        } catch (IOException e) {
            if (!closed) {
                dropped.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            sockets.remove(socket);
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        server.close();
        for (Socket socket : sockets) {
            socket.close();
        }
    }

    final class Connection {

        private final Socket socket;

        private Connection(Socket socket) {
            this.socket = socket;
        }

        /**
         * Reads a request without content and returns its path. The first message of a TLS client never ends like a
         * request, so for an {@code https} address, a server without TLS stalls here.
         */
        private String request() throws IOException {
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                int next = socket.getInputStream().read();
                if (next < 0) {
                    throw new IOException("The client has closed the connection");
                }
                // The type of a TLS handshake
                if (head.size() == 0 && next == 22) {
                    stall();
                }
                head.write(next);
            }
            return head.toString(StandardCharsets.ISO_8859_1).split(" ")[1];
        }

        /**
         * @param headers complete lines, without {@code Connection}
         */
        void head(int status, String... headers) throws IOException {
            StringBuilder head = new StringBuilder("HTTP/1.1 " + status + " Test\r\nConnection: close\r\n");
            for (String header : headers) {
                head.append(header).append("\r\n");
            }
            socket.getOutputStream().write(head.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
        }

        void body(byte[] part) throws IOException {
            socket.getOutputStream().write(part);
            sent.addAndGet(part.length);
        }

        /**
         * Sends nothing more until the client gives up.
         */
        void stall() throws IOException {
            waiting.release();
            while (socket.getInputStream().read() >= 0) {
                // Only the end is interesting.
            }
            throw new IOException("The client has closed the connection");
        }
    }
}
