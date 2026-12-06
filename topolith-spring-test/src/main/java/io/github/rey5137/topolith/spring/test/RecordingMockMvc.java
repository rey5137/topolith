package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Proxy;


import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;
import org.springframework.test.web.servlet.setup.MockMvcConfigurer;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.WebApplicationContext;

final class RecordingMockMvc {
    static final String MOCK_MVC_CUSTOMIZER =
            "org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer";

    private RecordingMockMvc() { }

    static void install(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        var beans = context.getBeanFactory();
        var customized = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<ConfigurableMockMvcBuilder<?>, Boolean>());
        java.util.function.Consumer<ConfigurableMockMvcBuilder<?>> customizeOnce = builder -> {
            synchronized (customized) {
                if (customized.add(builder)) { customize(builder, recorder, context); }
            }
        };
        beans.addBeanPostProcessor(new BeanPostProcessor() {
            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof ConfigurableMockMvcBuilder<?> builder) { customizeOnce.accept(builder); }
                return bean;
            }
        });
        // Keep the Boot test-autoconfiguration artifact optional, including across Boot package moves.
        if (!ClassUtils.isPresent(MOCK_MVC_CUSTOMIZER, context.getClassLoader())) { return; }
        Class<?> type = ClassUtils.resolveClassName(MOCK_MVC_CUSTOMIZER, context.getClassLoader());
        Object customizer = Proxy.newProxyInstance(context.getClassLoader(), new Class<?>[] {type, Ordered.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "customize" -> {
                        customizeOnce.accept((ConfigurableMockMvcBuilder<?>) args[0]);
                        yield null;
                    }
                    case "getOrder" -> Ordered.HIGHEST_PRECEDENCE;
                    case "toString" -> RecordingMockMvc.class.getName();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        beans.registerSingleton(RecordingMockMvc.class.getName(), customizer);
    }

    static void customize(ConfigurableMockMvcBuilder<?> builder, ModuleCallRecorder recorder,
            ConfigurableApplicationContext application) {
        var filter = new RecordingServletFilter(recorder,
                RecordingServletFilter.loopback(application.getBeanFactory()));
        builder.addFilters(filter).apply(new MockMvcConfigurer() {
            @Override public RequestPostProcessor beforeMockMvcCreated(ConfigurableMockMvcBuilder<?> ignored,
                    WebApplicationContext context) {
                return request -> {
                    request.setAttribute(RecordingServletFilter.TOKEN, recorder.httpToken());
                    return request;
                };
            }
        });
    }
}
