package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListenerFactory;
import org.springframework.context.event.EventListenerMethodProcessor;
import org.springframework.core.Ordered;
import org.springframework.transaction.event.TransactionalApplicationListener.SynchronizationCallback;
import org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.util.ReflectionUtils;

/** Each transaction synchronization owns a publication-time recorder snapshot, including rollback delivery. */
final class RecordingTransactionalListeners {
    private RecordingTransactionalListeners() { }

    static void install(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        var beans = context.getBeanFactory();
        for (String name : beans.getSingletonNames()) {
            if (!(beans.getSingleton(name) instanceof EventListenerMethodProcessor processor)) { continue; }
            // Factories are resolved by this BeanFactoryPostProcessor before recorder bean processing begins.
            recorder.reflection.configure(processor, name, () -> {
                var field = recorder.reflection.field(EventListenerMethodProcessor.class, "eventListenerFactories",
                        List.class);
                var factories = (List<?>) ReflectionUtils.getField(field, processor);
                if (factories != null) {
                    ReflectionUtils.setField(field, processor,
                            factories.stream().map(factory -> configure(recorder, factory)).toList());
                }
            });
        }
    }

    static Object configure(ModuleCallRecorder recorder, Object bean) {
        return bean instanceof TransactionalEventListenerFactory factory ? new Factory(recorder, factory) : bean;
    }

    private record Factory(ModuleCallRecorder recorder, TransactionalEventListenerFactory delegate)
            implements EventListenerFactory, Ordered {
        @Override public int getOrder() { return delegate.getOrder(); }
        @Override public boolean supportsMethod(Method method) { return delegate.supportsMethod(method); }
        @Override public ApplicationListener<?> createApplicationListener(String name, Class<?> type, Method method) {
            var listener = delegate.createApplicationListener(name, type, method);
            return listener.getClass() == TransactionalApplicationListenerMethodAdapter.class
                    ? new Listener(recorder, name, type, method) : listener;
        }
    }

    private static final class Listener extends TransactionalApplicationListenerMethodAdapter {
        private final ModuleCallRecorder recorder;
        private final String bean;
        private final Class<?> type;
        private final Method method;
        private final List<SynchronizationCallback> callbacks = new CopyOnWriteArrayList<>();

        Listener(ModuleCallRecorder recorder, String bean, Class<?> type, Method method) {
            super(bean, type, method);
            this.recorder = recorder;
            this.bean = bean;
            this.type = type;
            this.method = method;
        }

        @Override public void addCallback(SynchronizationCallback callback) { callbacks.add(callback); }

        @Override
        public void onApplicationEvent(ApplicationEvent event) {
            var snapshot = recorder.capture();
            var delivery = new TransactionalApplicationListenerMethodAdapter(bean, type, method) {
                @Override public void processEvent(ApplicationEvent published) {
                    try (var ignored = snapshot.setThreadLocals()) { Listener.super.processEvent(published); }
                }
            };
            callbacks.forEach(delivery::addCallback);
            delivery.onApplicationEvent(event);
        }
    }
}
