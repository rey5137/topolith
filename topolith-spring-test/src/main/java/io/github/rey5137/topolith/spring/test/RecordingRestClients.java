package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.NativeDetector;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestTemplate;

final class RecordingRestClients {
    private RecordingRestClients() { }

    static void install(ConfigurableListableBeanFactory beans, RecordingHttpSupport support, Supplier<URI> host) {
        beans.addBeanPostProcessor(new BeanPostProcessor() {
            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof TestRestTemplate client) {
                    return managed(support, client, host, "TestRestTemplate(" + name + ")");
                }
                return bean;
            }
        });
    }

    private static TestRestTemplate managed(RecordingHttpSupport support, TestRestTemplate client,
            Supplier<URI> host, String name) {
        support.managed(name, host);
        if (NativeDetector.inNativeImage()) {
            return nativeClient(support, client, host);
        }
        boolean[] configured = {false};
        var proxy = new ProxyFactory(client);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice((MethodInterceptor) invocation -> {
            synchronized (configured) {
                if (host.get() != null && !configured[0]) {
                    configure(support, client.getRestTemplate(), host, false, name);
                    configured[0] = true;
                }
            }
            Object result = invocation.proceed();
            return result instanceof TestRestTemplate derived ? managed(support, derived, host, name) : result;
        });
        return (TestRestTemplate) proxy.getProxy();
    }

    static TestRestTemplate nativeClient(RecordingHttpSupport support, TestRestTemplate client, Supplier<URI> host) {
        var builder = (org.springframework.boot.restclient.RestTemplateBuilder)
                RecordingTransports.field(client, "builder");
        var decorated = new TestRestTemplate(builder.additionalCustomizers(
                rest -> configureNative(support, rest, host)));
        decorated.setUriTemplateHandler(client.getRestTemplate().getUriTemplateHandler());
        return decorated;
    }

    static void configureNative(RecordingHttpSupport support, RestTemplate client, Supplier<URI> host) {
        var original = RecordingTransports.unwrap(client.getRequestFactory());
        org.springframework.http.client.ClientHttpRequestFactory[] guarded = {null};
        client.getInterceptors().add(interceptor(support, host));
        client.setRequestFactory((uri, method) -> {
            if (!support.guarded(false, host)) { return original.createRequest(uri, method); }
            synchronized (guarded) {
                if (guarded[0] == null) {
                    guarded[0] = RecordingTransports.guard(support, host, original, "TestRestTemplate");
                }
                return guarded[0].createRequest(uri, method);
            }
        });
    }

    static void configure(RecordingHttpSupport support, RestTemplate client, Supplier<URI> host,
            boolean requested, String name) {
        boolean guard = support.guarded(requested, host);
        support.register(name, guard);
        client.getInterceptors().add(interceptor(support, host));
        if (guard) {
            var original = client.getRequestFactory();
            var guarded = RecordingTransports.guard(support, host, original, name);
            if (guarded != original) { client.setRequestFactory(guarded); }
        }
    }

    static ClientHttpRequestInterceptor interceptor(RecordingHttpSupport support, Supplier<URI> host) {
        return (request, body, next) -> {
            request.getHeaders().remove(TestRecordingHeader.NAME);
            String token = support.token(request.getURI(), host);
            if (token != null) { request.getHeaders().set(TestRecordingHeader.NAME, token); }
            try { return next.execute(request, body); }
            finally { support.release(token); }
        };
    }
}
