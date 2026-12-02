package io.github.rey5137.topolith.spring.boot;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.web.client.RestClient;

import org.springframework.web.service.registry.HttpServiceProxyRegistry;

/** Asynchronous handshake diagnostics through each module's configured client (R-VAL-04, D-200). */
final class ExternalVersionCheck {
    private static final Pattern VERSION = Pattern.compile("^(\\d+)(?:[.-]\\S*)?$");
    private static final int MAX_LENGTH = 64;

    private ExternalVersionCheck() {
    }

    /** One warning line per external module that needs one, in id order. */
    static void check(BeanFactory beanFactory, TopologyResolver.Resolution resolution, Consumer<String> warn) {
        check(beanFactory, resolution, resolution.topology().idsOf(Mode.EXTERNAL), warn);
    }

    /** The same for the given modules only, such as one whose client a refresh rebuilt. */
    static void check(BeanFactory beanFactory, TopologyResolver.Resolution resolution, Set<String> ids,
            Consumer<String> warn) {
        // under lazy initialization the groups are not configured until the registry exists
        beanFactory.getBeanProvider(HttpServiceProxyRegistry.class).getIfAvailable();
        ExternalClientBuilders clients = beanFactory.getBean(ExternalErrorsConfiguration.CLIENTS_BEAN,
                ExternalClientBuilders.class);
        for (String id : ids) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            RestClient.Builder builder = clients.get(id);
            if (builder == null) {
                continue;
            }
            String path = "/" + id + ModuleHandshake.PATH;
            String failure = null;
            ModuleHandshake report = null;
            try {
                report = builder.build().get().uri(ModuleHandshake.PATH).exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new HandshakeFailure("it answered HTTP " + response.getStatusCode().value());
                    }
                    byte[] bytes = response.getBody().readNBytes(ModuleHandshake.MAX_BYTES + 1);
                    if (bytes.length > ModuleHandshake.MAX_BYTES) {
                        throw new HandshakeFailure("it answered with a handshake over 256 KiB");
                    }
                    try {
                        var parsed = ModuleHandshake.read(new String(bytes, StandardCharsets.UTF_8), id);
                        if (major(parsed.apiVersion()).isEmpty()) { throw new IllegalArgumentException(); }
                        return parsed;
                    } catch (ModuleHandshake.UnsupportedFormat e) {
                        throw new HandshakeFailure(e.getMessage());
                    } catch (IllegalArgumentException e) {
                        throw new HandshakeFailure("it answered without a readable version or handshake"
                                + " (expected formatVersion 1)");
                    }
                });
            } catch (HandshakeFailure e) {
                failure = e.getMessage();
            } catch (RuntimeException e) {
                failure = "it could not be reached (" + e.getClass().getSimpleName() + ")";
            }
            if (failure != null) {
                warn.accept(new Diagnostic(TopolithCode.TL0015, "the handshake of external module '" + id
                        + "' was not read from " + path + ": " + failure + ".", "Expose the module with topolith"
                        + ".modules." + id + ".expose.enabled=true so listeners can verify its events,"
                        + " and let this host"
                        + " reach " + path + ".").toString());
                continue;
            }
            if (Thread.currentThread().isInterrupted()) { return; }
            String host = resolution.hostApiVersions().get(id);
            if (host != null && !major(report.apiVersion()).orElseThrow().equals(TopologyResolver.major(host))) {
                warn.accept(new Diagnostic(TopolithCode.TL0023, "module '" + id + "' has API version " + host
                        + " and the remote provider reports " + report.apiVersion() + ".",
                        "Align the host API JAR and the remote provider's major versions.").toString());
            }
            var runtime = beanFactory.getBean(EventTransportRuntime.class);
            for (var subscription : runtime.subscriptions()) {
                String type = subscription.eventType();
                if (!id.equals(runtime.events().publishers().get(type))) { continue; }
                String destination = subscription.destination();
                var entry = report.externalized().get(type);
                if ((!report.transport() || entry == null || !entry.destination().equals(destination)
                        || !entry.broker().equals(runtime.transport().broker(destination)))
                        && clients.firstEventWarning(id, type)) {
                    warn.accept(new Diagnostic(TopolithCode.TL0078, "publisher module '" + id + "' does not externalize"
                            + " listened event '" + type + "' with this subscription's broker and destination.",
                            "Align event externalization, broker per destination and destination on both hosts.")
                            .toString());
                }
            }
        }
    }

    private static final class HandshakeFailure extends RuntimeException {
        HandshakeFailure(String message) { super(message); }
    }

    private static Optional<BigInteger> major(String body) {
        if (body == null || body.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        Matcher matcher = VERSION.matcher(body.trim());
        return matcher.matches() ? Optional.of(new BigInteger(matcher.group(1))) : Optional.empty();
    }
}
