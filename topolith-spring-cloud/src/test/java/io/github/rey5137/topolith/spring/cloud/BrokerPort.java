package io.github.rey5137.topolith.spring.cloud;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A local port that refuses connections until {@link #open()}, then forwards each one to the broker. */
final class BrokerPort implements AutoCloseable {
    final int port;
    private final String host;
    private final int target;
    private final List<java.io.Closeable> open = new CopyOnWriteArrayList<>();

    BrokerPort(String host, int target) throws IOException {
        this.host = host;
        this.target = target;
        try (var probe = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
    }

    void open() throws IOException {
        var server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        open.add(server);
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    var client = server.accept();
                    var upstream = new Socket(host, target);
                    open.add(client);
                    open.add(upstream);
                    pipe(client, upstream);
                    pipe(upstream, client);
                } catch (IOException closed) { return; }
            }
        });
    }

    private void pipe(Socket from, Socket to) {
        Thread.ofVirtual().start(() -> {
            try { from.getInputStream().transferTo(to.getOutputStream()); }
            catch (IOException ignored) { /* either side closed */ }
            finally { quietly(from); quietly(to); }
        });
    }

    @Override public void close() { open.forEach(BrokerPort::quietly); }

    private static void quietly(java.io.Closeable closeable) {
        try { closeable.close(); } catch (IOException ignored) { /* already closed */ }
    }
}
