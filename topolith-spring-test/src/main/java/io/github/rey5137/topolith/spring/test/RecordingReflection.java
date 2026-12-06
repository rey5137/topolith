package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/** Resolves Spring integration capabilities during setup, before changing a bean. */
final class RecordingReflection {
    private static final Logger LOG = LoggerFactory.getLogger(RecordingReflection.class);
    private final BiFunction<Class<?>, String, Field> lookup;
    private final Map<Key, Field> fields = new HashMap<>();
    private final Map<Object, Boolean> configured = new IdentityHashMap<>();

    RecordingReflection() { this(ReflectionUtils::findField); }

    RecordingReflection(BiFunction<Class<?>, String, Field> lookup) { this.lookup = lookup; }

    synchronized void configure(Object bean, String beanName, Runnable setup) {
        if (configured.containsKey(bean)) { return; }
        try {
            setup.run();
            configured.put(bean, true);
        } catch (RuntimeException | LinkageError failure) {
            configured.put(bean, false);
            LOG.warn("Skipping automatic recording for bean '{}': {}; use TopolithRecordingExecutors explicitly",
                    beanName, failure.getMessage());
        }
    }

    synchronized boolean configured(Object bean) { return Boolean.TRUE.equals(configured.get(bean)); }

    synchronized boolean skipped(Object bean) { return Boolean.FALSE.equals(configured.get(bean)); }

    Field field(String owner, String name, Class<?> type) {
        return field(ClassUtils.resolveClassName(owner, RecordingReflection.class.getClassLoader()), name, type);
    }

    synchronized Field field(Class<?> owner, String name, Class<?> type) {
        return fields.computeIfAbsent(new Key(owner, name), key -> {
            Field field = lookup.apply(owner, name);
            if (field == null || !type.isAssignableFrom(field.getType())) {
                throw new IllegalStateException("Unavailable Spring field " + owner.getName() + "." + name);
            }
            ReflectionUtils.makeAccessible(field);
            return field;
        });
    }

    private record Key(Class<?> owner, String name) { }
}
