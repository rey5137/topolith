package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.scheduling.annotation.Async;
import org.springframework.util.ClassUtils;

/** Validates the listeners of activated modules without linking optional Modulith or transaction annotations. */
final class EventListenerCheck implements SmartInitializingSingleton {
    private static final String MODULE_LISTENER = "org.springframework.modulith.events.ApplicationModuleListener";
    private static final String TRANSACTIONAL = "org.springframework.transaction.event.TransactionalEventListener";
    private final ConfigurableListableBeanFactory beans;

    EventListenerCheck(ConfigurableListableBeanFactory beans) { this.beans = beans; }

    @Override
    public void afterSingletonsInstantiated() {
        var resolution = beans.getBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class);
        ClassLoader loader = beans.getBeanClassLoader();
        var found = beans.containsBean(RecordedDescriptors.BEAN_NAME)
                ? DescriptorDiscovery.recorded(beans.getBean(RecordedDescriptors.class), loader)
                : DescriptorDiscovery.discover(loader);
        Map<String, String> publishers = new TreeMap<>();
        found.apis().forEach(api -> api.publishes().forEach(type -> publishers.put(type, api.id())));
        found.modules().forEach(module -> module.publishes().forEach(type -> publishers.put(type, module.id())));
        List<Diagnostic> problems = new ArrayList<>();
        publishers.forEach((name, owner) -> {
            // a none module contributes nothing (INV-2) and an unresolvable class keeps the resolver's diagnostic
            if (!resolution.topology().known().contains(owner) || resolution.topology().mode(owner) == Mode.NONE) {
                return;
            }
            Class<?> event = ClassUtils.isPresent(name, loader) ? ClassUtils.resolveClassName(name, loader) : null;
            String kind = event == null ? null : disallowedKind(event);
            if (kind != null) {
                problems.add(new Diagnostic(TopolithCode.TL0068, "Event '" + name + "' published by module '" + owner
                        + "' is " + kind + ".", "Mark only a record or a final, concrete top-level or static nested"
                        + " class with @TopolithEvent: events are routed by exact class (D-204)."));
            }
        });
        if (!problems.isEmpty()) { throw new TopolithException(problems); }
        if (publishers.isEmpty()) { return; }
        for (String name : beans.getBeanDefinitionNames()) {
            String owner = resolution.definitionOwner(beans.getBeanDefinition(name)).orElse(null);
            if (owner == null || !resolution.topology().internal().contains(owner)) { continue; }
            Class<?> type = AutoProxyUtils.determineTargetClass(beans, name);
            if (type == null) { continue; }
            Class<?> target = ClassUtils.getUserClass(type);
            var methods = MethodIntrospector.selectMethods(target, (MethodIntrospector.MetadataLookup<EventListener>)
                    method -> AnnotatedElementUtils.findMergedAnnotation(method, EventListener.class));
            methods.forEach((method, annotation) -> {
                List<ResolvableType> accepted = new ArrayList<>(Arrays.stream(annotation.classes())
                        .map(ResolvableType::forClass).toList());
                if (accepted.isEmpty()) {
                    for (int index = 0; index < method.getParameterCount(); index++) {
                        accepted.add(ResolvableType.forMethodParameter(method, index, target));
                    }
                }
                for (var publisher : publishers.entrySet()) {
                    if (owner.equals(publisher.getValue())) { continue; }
                    Class<?> event = ClassUtils.resolveClassName(publisher.getKey(), loader);
                    if (accepted.stream().noneMatch(candidate -> accepts(candidate, event))) { continue; }
                    if (!valid(method, target)) {
                        problems.add(new Diagnostic(TopolithCode.TL0071, "Cross-module listener '" + target.getName()
                                + "#" + method.getName() + "' in module '" + owner + "' accepts event '"
                                + publisher.getKey() + "' from '" + publisher.getValue() + "'.",
                                "Use @ApplicationModuleListener or @TransactionalEventListener(AFTER_COMMIT)"
                                        + " with @Async in every placement."));
                    }
                }
            });
        }
        if (!problems.isEmpty()) { throw new TopolithException(problems); }
    }

    /** Why a published type cannot be routed by exact class (D-204), or null for a record or final, concrete class. */
    private static String disallowedKind(Class<?> type) {
        if (type.isAnnotation()) { return "an annotation"; }
        if (type.isInterface()) { return "an interface"; }
        if (type.isEnum()) { return "an enum"; }
        if (type.isArray() || type.isPrimitive()) { return "not a record or a final class"; }
        if (Modifier.isAbstract(type.getModifiers())) { return "an abstract class"; }
        if (!type.isRecord() && !Modifier.isFinal(type.getModifiers())) { return "a non-final class"; }
        if (type.isMemberClass() && !Modifier.isStatic(type.getModifiers())) { return "an inner class"; }
        return type.isLocalClass() || type.isAnonymousClass() ? "a local or anonymous class" : null;
    }

    private static boolean accepts(ResolvableType listener, Class<?> event) {
        if (listener.isAssignableFrom(event)) { return true; }
        return !ApplicationEvent.class.isAssignableFrom(event) && listener.isAssignableFrom(
                ResolvableType.forClassWithGenerics(PayloadApplicationEvent.class, event));
    }

    private static boolean valid(Method method, Class<?> type) {
        var annotations = MergedAnnotations.from(method, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY);
        if (annotations.isPresent(MODULE_LISTENER)) { return true; }
        var transactional = annotations.get(TRANSACTIONAL);
        return transactional.isPresent()
                && transactional.getValue("phase").map(value -> value.toString().equals("AFTER_COMMIT")).orElse(false)
                && (AnnotatedElementUtils.hasAnnotation(method, Async.class)
                        || AnnotatedElementUtils.hasAnnotation(type, Async.class));
    }
}
