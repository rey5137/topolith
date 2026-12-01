package io.github.rey5137.topolith.spring.boot;

import java.util.List;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;

/** Checks ownership of discovered handler beans; declarations are checked separately from classes. */
final class AudienceCheck {
    @FunctionalInterface
    interface Ownership {
        boolean owned(HandlerMethod handler, String id, TopologyResolver.Resolution resolution);
    }

    private AudienceCheck() {
    }

    static void check(ListableBeanFactory beans, TopologyResolver.Resolution resolution,
            List<HandlerMethod> handlers, Ownership ownership, List<Diagnostic> problems) {
        ClassLoader loader = beans instanceof ConfigurableListableBeanFactory factory
                ? factory.getBeanClassLoader() : ClassUtils.getDefaultClassLoader();
        if (!(beans instanceof ConfigurableListableBeanFactory factory
                && factory.containsSingleton(RecordedTopology.BEAN_NAME))) {
            AudienceClasses.check(resolution, loader, problems);
        }
        for (HandlerMethod handler : handlers) {
            Class<?> type = ClassUtils.getUserClass(handler.getBeanType());
            String classOwner = resolution.topology().ownerOfClass(type.getName()).orElse(null);
            if (classOwner != null && !resolution.topology().internal().contains(classOwner)) {
                continue;
            }
            if (resolution.topology().internal().stream().anyMatch(id -> ownership.owned(handler, id, resolution))) {
                continue;
            }
            if (AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), Audience.class) != null
                    || type.getDeclaredAnnotation(Audience.class) != null
                    || type.getPackage().getAnnotation(Audience.class) != null) {
                AudienceClasses.misplaced("handler " + type.getName() + " is not owned by an internal module",
                        problems);
            }
        }
    }
}
