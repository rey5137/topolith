package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import org.apache.commons.logging.LogFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.test.http.server.LocalTestWebServer;
import org.springframework.util.ClassUtils;

/** Context-local installation and policy for R-TEST-07's optional HTTP adapters. */
final class RecordingHttpSupport {
    private final ModuleCallRecorder recorder;
    private final boolean guard;
    private final Set<String> unguarded = new TreeSet<>();
    private final Set<String> warned = new TreeSet<>();
    private final java.util.Map<String, Supplier<URI>> managed = new java.util.LinkedHashMap<>();

    private RecordingHttpSupport(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        this.recorder = recorder;
        guard = context.getEnvironment().getProperty("topolith.test.record-calls.redirect-guard", Boolean.class, false);
    }

    static void install(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        var support = new RecordingHttpSupport(context, recorder);
        var beans = context.getBeanFactory();
        beans.registerSingleton(RecordingHttpSupport.class.getName(), support);
        var loader = context.getClassLoader();
        Supplier<URI> host = () -> {
            var server = LocalTestWebServer.get(context);
            if (server == null || context.getEnvironment().getProperty("local.server.port") == null) { return null; }
            return URI.create(server.uri());
        };
        if (ClassUtils.isPresent("org.springframework.boot.resttestclient.TestRestTemplate", loader)) {
            RecordingRestClients.install(beans, support, host);
            recorder.capability("test-rest-template");
        }
        if (ClassUtils.isPresent("org.springframework.test.web.servlet.client.RestTestClient", loader)) {
            RecordingRestTestClients.install(beans, support, host);
        }
        if (ClassUtils.isPresent("org.springframework.web.reactive.function.client.WebClient", loader)
                && ClassUtils.isPresent("reactor.core.publisher.Mono", loader)
                && ClassUtils.isPresent("org.springframework.test.web.reactive.server.WebTestClient", loader)) {
            RecordingReactiveClients.install(beans, support, host);
            recorder.capability("web-test-client");
        }
        if (ClassUtils.isPresent("jakarta.servlet.Filter", loader)
                && ClassUtils.isPresent("org.springframework.web.servlet.DispatcherServlet", loader)
                && ClassUtils.isPresent("org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder",
                        loader)) {
            RecordingMockMvc.install(context, recorder);
            recorder.capability("mock-mvc");
        }
    }

    static RecordingHttpSupport get(ConfigurableApplicationContext context) {
        if (!context.containsBean(RecordingHttpSupport.class.getName())) {
            return null;
        }
        return context.getBean(RecordingHttpSupport.class);
    }

    boolean guarded(boolean requested) { return requested || guard; }

    boolean guarded(boolean requested, Supplier<URI> host) {
        URI uri = host.get();
        return guarded(requested) && (uri == null || !"https".equalsIgnoreCase(uri.getScheme()));
    }

    void release(String token) {
        recorder.releaseHttpToken(token);
        warnUnguarded();
    }

    synchronized void register(String client, boolean guarded) {
        if (!guarded) { unguarded.add(client); }
    }

    synchronized void managed(String client, Supplier<URI> host) { managed.put(client, host); }

    String token(URI target, Supplier<URI> host) {
        warnUnguarded();
        return sameHost(target, host.get()) ? recorder.httpToken() : null;
    }

    private void warnUnguarded() {
        synchronized (this) {
            managed.forEach((client, origin) -> {
                if (origin.get() != null) { register(client, guarded(false, origin)); }
            });
            if (!warned.containsAll(unguarded)) {
                warned.addAll(unguarded);
                LogFactory.getLog(RecordingHttpSupport.class).warn("Unguarded recording clients: " + unguarded
                        + "; redirects may forward X-Topolith-Test-Recording. Opt in per client or set "
                        + "topolith.test.record-calls.redirect-guard=true. HTTPS retains its TLS transport; "
                        + "the redirect guard is skipped for HTTPS hosts and unsupported transports.");
            }
        }
    }

    static boolean sameHost(URI left, URI right) {
        return left != null && right != null && left.getHost() != null && right.getHost() != null
                && left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost().equalsIgnoreCase(right.getHost()) && port(left) == port(right);
    }

    private static int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
