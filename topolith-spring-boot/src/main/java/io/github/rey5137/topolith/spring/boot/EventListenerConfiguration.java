package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ApplicationListenerMethodAdapter;
import org.springframework.context.event.EventListenerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.util.ClassUtils;

@Configuration(proxyBeanMethods = false)
@Import(EventTransactionalListeners.class)
class EventListenerConfiguration {
    static final String CONDITIONAL = "org.springframework.modulith.events.core.ConditionalEventListener";

    @Bean
    EventPublicationCapture topolithEventPublicationCapture(ConfigurableListableBeanFactory beans,
            org.springframework.context.ApplicationEventPublisher publisher) {
        return new EventPublicationCapture(beans, publisher);
    }

    @Bean
    static EventListenerFactory topolithEventListenerFactory(ConfigurableListableBeanFactory beans) {
        return new Factory(new EventDeliveryPolicy(beans));
    }

    @Bean
    static BeanPostProcessor topolithEventListenerContext(ConfigurableListableBeanFactory beans) {
        return new EventListenerContext(beans);
    }

    static boolean externalizer(Method method) {
        return ClassUtils.getAllInterfacesForClassAsSet(method.getDeclaringClass()).stream()
                .anyMatch(type -> type.getName().equals(CONDITIONAL));
    }

    static boolean transactional(Method method) {
        return MergedAnnotations.from(method)
                .isPresent("org.springframework.transaction.event.TransactionalEventListener");
    }

    private record Factory(EventDeliveryPolicy policy) implements EventListenerFactory, Ordered {
        @Override public int getOrder() { return 20; }
        @Override public boolean supportsMethod(Method method) {
            return !transactional(method) && !externalizer(method);
        }
        @Override public ApplicationListener<?> createApplicationListener(String bean, Class<?> type, Method method) {
            return new Local(bean, type, method, policy);
        }
    }

    private static final class Local extends ApplicationListenerMethodAdapter {
        private final String bean;
        private final EventDeliveryPolicy policy;

        Local(String bean, Class<?> type, Method method, EventDeliveryPolicy policy) {
            super(bean, type, method);
            this.bean = bean;
            this.policy = policy;
        }

        @Override public boolean shouldHandle(ApplicationEvent event) {
            return policy.accepts(bean, event, false) && super.shouldHandle(policy.invocation(event));
        }

        @Override public void onApplicationEvent(ApplicationEvent event) {
            if (policy.accepts(bean, event, false)) { processEvent(event); }
        }

        @Override public void processEvent(ApplicationEvent event) {
            ApplicationEvent delivery = policy.delivery(bean, event);
            try (var ignored = policy.context(delivery)) { super.processEvent(policy.invocation(delivery)); }
            catch (RuntimeException | Error failure) { throw failure; }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        }
    }
}
