package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;
import java.util.Map;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.AsyncAnnotationAdvisor;
import org.springframework.util.ClassUtils;

/** Carries context across the listener's async invocation without changing its executor bean (D-195). */
final class EventListenerContext implements BeanPostProcessor {
    private static final String CAPTURED = EventListenerContext.class.getName();
    private final ConfigurableListableBeanFactory beans;
    private final StaticMethodMatcherPointcut listeners = new StaticMethodMatcherPointcut() {
        @Override public boolean matches(Method method, Class<?> target) {
            return AnnotatedElementUtils.hasAnnotation(ClassUtils.getMostSpecificMethod(method, target),
                    EventListener.class);
        }
    };

    private record Captured(ContextPropagation propagation, Map<String, String> headers, String module) { }

    EventListenerContext(ConfigurableListableBeanFactory beans) { this.beans = beans; }

    @Override public Object postProcessAfterInitialization(Object bean, String name) {
        if (!(bean instanceof Advised advised)) { return bean; }
        var advisors = advised.getAdvisors();
        for (int index = 0; index < advisors.length; index++) {
            if (!(advisors[index] instanceof AsyncAnnotationAdvisor)) { continue; }
            advised.addAdvisor(index + 1, new DefaultPointcutAdvisor(listeners, (MethodInterceptor) invocation -> {
                Object value = ((ProxyMethodInvocation) invocation).getUserAttribute(CAPTURED);
                if (!(value instanceof Captured captured)) { return invocation.proceed(); }
                try (var ignored = EventContext.open(captured.propagation(), captured.headers(), captured.module())) {
                    return invocation.proceed();
                }
            }));
            advised.addAdvisor(index, new DefaultPointcutAdvisor(listeners, (MethodInterceptor) invocation -> {
                var context = beans.getBeanProvider(ContextPropagation.class).getIfAvailable();
                String module = EventContext.module();
                if (context != null && module != null) {
                    ((ProxyMethodInvocation) invocation).setUserAttribute(CAPTURED,
                            new Captured(context, context.headers(), module));
                }
                return invocation.proceed();
            }));
            break;
        }
        return bean;
    }
}
