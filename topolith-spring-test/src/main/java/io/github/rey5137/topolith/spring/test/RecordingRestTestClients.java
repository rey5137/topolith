package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.util.function.Supplier;

import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.test.web.servlet.client.RestTestClient;

final class RecordingRestTestClients {
    private RecordingRestTestClients() { }

    static void install(ConfigurableListableBeanFactory beans, RecordingHttpSupport support, Supplier<URI> host) {
        beans.addBeanPostProcessor(new BeanPostProcessor() {
            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                if (!(bean instanceof RestTestClient client)) { return bean; }
                support.managed("RestTestClient(" + name + ")", host);
                RestTestClient[] cached = {null};
                return java.lang.reflect.Proxy.newProxyInstance(client.getClass().getClassLoader(),
                        new Class<?>[] {RestTestClient.class}, (proxy, method, args) -> {
                            if (host.get() == null) {
                                return AopUtils.invokeJoinpointUsingReflection(client, method, args);
                            }
                            RestTestClient decorated;
                            synchronized (cached) {
                                if (cached[0] == null) {
                                    boolean guard = support.guarded(false, host);
                                    support.register("RestTestClient(" + name + ")", guard);
                                    var builder = client.mutate()
                                            .requestInterceptor(RecordingRestClients.interceptor(support, host));
                                    if (guard) {
                                        var restBuilder = (org.springframework.web.client.RestClient.Builder)
                                                RecordingTransports.field(builder, "restClientBuilder");
                                        restBuilder.requestFactory(RecordingTransports.guard(support, host,
                                                RecordingTransports.requestFactory(restBuilder),
                                                "RestTestClient(" + name + ")"));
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
}
