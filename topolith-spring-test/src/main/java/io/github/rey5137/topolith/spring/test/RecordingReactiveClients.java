package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;

final class RecordingReactiveClients {
    private RecordingReactiveClients() { }

    static void install(ConfigurableListableBeanFactory beans, RecordingHttpSupport support, Supplier<URI> host) {
        beans.addBeanPostProcessor(new BeanPostProcessor() {
            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                if (!(bean instanceof WebTestClient client)) { return bean; }
                support.managed("WebTestClient(" + name + ")", host);
                WebTestClient[] cached = {null};
                return java.lang.reflect.Proxy.newProxyInstance(client.getClass().getClassLoader(),
                        new Class<?>[] {WebTestClient.class}, (proxy, method, args) -> {
                            if (host.get() == null) {
                                return AopUtils.invokeJoinpointUsingReflection(client, method, args);
                            }
                            WebTestClient decorated;
                            synchronized (cached) {
                                if (cached[0] == null) {
                                    boolean guard = support.guarded(false, host);
                                    support.register("WebTestClient(" + name + ")", guard);
                                    var builder = client.mutate().filter(filter(support, host));
                                    if (guard) {
                                        builder.clientConnector(RecordingTransports.connector(builder, host, support,
                                                "WebTestClient(" + name + ")"));
                                    }
                                    cached[0] = builder.build();
                                }
                                decorated = cached[0];
                            }
                            return AopUtils.invokeJoinpointUsingReflection(decorated, method, args);
                        });
            }
        });
    }

    static ExchangeFilterFunction filter(RecordingHttpSupport support, Supplier<URI> host) {
        return (request, next) -> {
            String token = support.token(request.url(), host);
            var outgoing = ClientRequest.from(request).headers(headers -> {
                headers.remove(TestRecordingHeader.NAME);
                if (token != null) { headers.set(TestRecordingHeader.NAME, token); }
            }).build();
            try {
                return next.exchange(outgoing).doFinally(signal -> support.release(token));
            } catch (RuntimeException | Error e) {
                support.release(token); // a filter or connector that throws instead of returning an error Mono
                throw e;
            }
        };
    }
}
