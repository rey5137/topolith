package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.IOException;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.order.OrderController;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Descriptors for four modules: {@code order} and {@code stock} (audience mobile, each with its fixture classes
 * beside its descriptor), {@code user} (mobile) and {@code ledger} (partner), plus a stub HTTP provider.
 */
final class GatewayFixtures {
    static final String FIXTURE = "io.github.rey5137.topolith.spring.cloud.gateway.fixture";

    private GatewayFixtures() {
    }

    static void descriptors(Path root) throws Exception {
        module(root, "order", Set.of("mobile"));
        module(root, "user", Set.of("mobile"));
        module(root, "stock", Set.of("mobile"));
        module(root, "ledger", Set.of("partner"));
        Path source = Path.of(OrderController.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        for (String id : List.of("order", "stock")) {
            Path relative = Path.of((FIXTURE + "." + id).replace('.', '/'));
            try (var files = Files.walk(source.resolve(relative))) {
                for (Path entry : files.filter(Files::isRegularFile).toList()) {
                    Path target = root.resolve(source.relativize(entry));
                    Files.createDirectories(target.getParent());
                    Files.copy(entry, target);
                }
            }
        }
    }

    /** Adds the {@code plain} module, declaring no audience, with its {@code PlainController} beside its descriptor. */
    static void plain(Path root) throws Exception {
        module(root, "plain", Set.of());
        Path source = Path.of(OrderController.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path relative = Path.of((FIXTURE + ".plain").replace('.', '/'));
        try (var files = Files.walk(source.resolve(relative))) {
            for (Path entry : files.filter(Files::isRegularFile).toList()) {
                Path target = root.resolve(source.relativize(entry));
                Files.createDirectories(target.getParent());
                Files.copy(entry, target);
            }
        }
    }

    private static void module(Path root, String id, Set<String> audiences) throws IOException {
        Path file = root.resolve("META-INF/topolith/modules/" + id + ".properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder(id).packageName(FIXTURE + "." + id)
                    .apiPackages(List.of(FIXTURE + "." + id + ".api")).apiVersion("1.0.0")
                    .audiences(audiences).build(), out);
        }
    }

    /**
     * The fixture root in front of {@code parent}; its resources first, so a root copy wins. Resources whose URL
     * contains a {@code hidden} marker are left out, so a jar hidden by a {@code FilteredClassLoader} parent also
     * loses its {@code AutoConfiguration.imports}, as when it is truly absent.
     */
    static URLClassLoader loader(Path root, ClassLoader parent, String... hidden) {
        try {
            return new URLClassLoader(new URL[] {root.toUri().toURL()}, parent) {
                @Override
                public URL getResource(String name) {
                    URL own = findResource(name);
                    URL found = own != null ? own : super.getResource(name);
                    return found == null || shown(found) ? found : null;
                }

                @Override
                public Enumeration<URL> getResources(String name) throws IOException {
                    List<URL> shown = new ArrayList<>();
                    for (URL url : Collections.list(super.getResources(name))) {
                        if (shown(url)) {
                            shown.add(url);
                        }
                    }
                    return Collections.enumeration(shown);
                }

                private boolean shown(URL url) {
                    return Arrays.stream(hidden).noneMatch(marker -> url.toString().contains(marker));
                }
            };
        } catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }

    static TopolithException fails(Throwable startup, TopolithCode code, String... texts) {
        assertNotNull(startup, "the context should have failed to start");
        TopolithException failure = null;
        for (Throwable cause = startup; cause != null && failure == null; cause = cause.getCause()) {
            failure = cause instanceof TopolithException topolith ? topolith : null;
        }
        if (failure == null) {
            return fail("no TopolithException in " + startup);
        }
        assertEquals(List.of(code), failure.diagnostics().stream().map(d -> d.code()).distinct().toList(),
                failure.getMessage());
        for (String text : texts) {
            assertTrue(failure.getMessage().contains(text), failure.getMessage());
        }
        return failure;
    }

    static int port(AssertableWebApplicationContext context) {
        return context.getSourceApplicationContext(ServletWebServerApplicationContext.class).getWebServer().getPort();
    }

    static HttpResponse<String> send(int port, HttpRequest.Builder request) throws Exception {
        return HttpClient.newHttpClient().send(request.timeout(Duration.ofSeconds(20)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static HttpRequest.Builder at(int port, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    /** One request the stub received. */
    record Received(String method, String uri, String trace, String body) {
    }

    /** A provider host on a free port that records each request and answers with {@code answer}. */
    static final class Stub implements AutoCloseable {
        final List<Received> received = new CopyOnWriteArrayList<>();
        private final HttpServer server;

        Stub(Function<HttpExchange, Integer> answer) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                received.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("X-Trace"), body));
                int status = answer.apply(exchange);
                byte[] reply = ("stub " + exchange.getRequestURI().getRawPath()).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("X-Stub", "yes");
                exchange.sendResponseHeaders(status, reply.length);
                exchange.getResponseBody().write(reply);
                exchange.close();
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
