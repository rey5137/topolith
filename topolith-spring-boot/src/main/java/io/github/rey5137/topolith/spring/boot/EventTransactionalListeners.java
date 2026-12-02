package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListenerFactory;
import org.springframework.core.Ordered;
import org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.transaction.event.TransactionalEventListener")
class EventTransactionalListeners {
    @Bean
    static EventListenerFactory topolithTransactionalListenerFactory(ConfigurableListableBeanFactory beans) {
        return new Factory(new EventDeliveryPolicy(beans), false);
    }

    /** Consult optional externalizer capability before Modulith stores a publication (D-177). */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = EventListenerConfiguration.CONDITIONAL)
    static class ModulithListeners {
        @Bean
        static EventListenerFactory topolithExternalizerListenerFactory(ConfigurableListableBeanFactory beans) {
            return new Factory(new EventDeliveryPolicy(beans), true);
        }
    }

    private record Factory(EventDeliveryPolicy policy, boolean externalizer) implements EventListenerFactory, Ordered {
        @Override public int getOrder() { return externalizer ? 19 : 20; }
        @Override public boolean supportsMethod(Method method) {
            return EventListenerConfiguration.transactional(method)
                    && EventListenerConfiguration.externalizer(method) == externalizer;
        }
        @Override public ApplicationListener<?> createApplicationListener(String bean, Class<?> type, Method method) {
            return new Transactional(bean, type, method, policy, externalizer);
        }
    }

    static class Transactional extends TransactionalApplicationListenerMethodAdapter {
        private final String bean;
        private final EventDeliveryPolicy policy;
        private final boolean externalizer;

        public Transactional(String bean, Class<?> type, Method method, EventDeliveryPolicy policy,
                boolean externalizer) {
            super(bean, type, method);
            this.bean = bean;
            this.policy = policy;
            this.externalizer = externalizer;
        }

        boolean supportsPayload(Object payload) throws ReflectiveOperationException {
            return (boolean) getTargetBean().getClass().getMethod("supports", Object.class)
                    .invoke(getTargetBean(), payload);
        }

        @Override public boolean shouldHandle(ApplicationEvent event) {
            return acceptsPlacement(event) && super.shouldHandle(policy.invocation(event));
        }

        private boolean acceptsPlacement(ApplicationEvent event) {
            if (!policy.accepts(bean, event, externalizer)) { return false; }
            try {
                return !externalizer || supportsPayload(EventDeliveryPolicy.payload(event));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot query event externalizer capability", failure);
            }
        }

        @Override public void onApplicationEvent(ApplicationEvent event) {
            if (acceptsPlacement(event)) { super.onApplicationEvent(policy.delivery(bean, event)); }
        }

        @Override public void processEvent(ApplicationEvent event) {
            ApplicationEvent delivery = policy.delivery(bean, event);
            try (var ignored = policy.context(delivery)) { super.processEvent(policy.invocation(delivery)); }
            catch (RuntimeException | Error failure) { throw failure; }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        }
    }
}
