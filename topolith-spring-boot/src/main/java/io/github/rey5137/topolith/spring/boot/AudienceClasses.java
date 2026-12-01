package io.github.rey5137.topolith.spring.boot;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.util.ReflectionUtils;

/** Checks the same module classes used by the descriptor processor, independently of active beans. */
final class AudienceClasses {
    private static final String CONTROLLER = "org.springframework.stereotype.Controller";
    private static final String MAPPING = "org.springframework.web.bind.annotation.RequestMapping";

    private record Handler(Class<?> type, Method method) {
    }

    private AudienceClasses() {
    }

    static void check(TopologyResolver.Resolution resolution, ClassLoader loader, List<Diagnostic> problems) {
        for (ModuleDescriptor module : resolution.topology().graph().modules()) {
            if (resolution.topology().internal().contains(module.id())) {
                checkModule(module, resolution, loader, problems);
            }
        }
    }

    private static void checkModule(ModuleDescriptor module, TopologyResolver.Resolution resolution,
            ClassLoader loader, List<Diagnostic> problems) {
        List<Class<?>> classes = classes(module, resolution, loader);
        List<Handler> handlers = new ArrayList<>();
        Set<String> names = new TreeSet<>();
        for (Class<?> type : classes) {
            if (type.isInterface() || Modifier.isAbstract(type.getModifiers())
                    || !MergedAnnotations.from(type, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY)
                            .isPresent(CONTROLLER)) {
                continue;
            }
            for (Method method : ReflectionUtils.getUniqueDeclaredMethods(type)) {
                if (!mapped(type, method, new HashSet<>())) {
                    continue;
                }
                handlers.add(new Handler(type, method));
                Audience audience = effectiveAudience(type, method);
                if (audience != null) {
                    names.addAll(Arrays.asList(audience.value()));
                }
            }
        }
        for (Class<?> type : classes) {
            if (type.getName().endsWith(".package-info")) {
                continue;
            }
            Audience audience = type.getDeclaredAnnotation(Audience.class);
            if (audience != null) {
                validate(audience, "class " + type.getName(), problems);
                if (handlers.stream().noneMatch(handler -> handler.type().equals(type))) {
                    misplaced("class " + type.getName() + " has no owned handler", problems);
                }
            }
            for (Method method : type.getDeclaredMethods()) {
                audience = method.getDeclaredAnnotation(Audience.class);
                if (audience != null) {
                    validate(audience, "method " + method, problems);
                    if (handlers.stream().noneMatch(handler -> sameHandler(method, handler))) {
                        misplaced("method " + method + " is not an owned handler", problems);
                    }
                }
            }
        }
        Set<Package> packages = new HashSet<>();
        for (Class<?> type : classes) {
            Package pkg = type.getPackage();
            if (packages.add(pkg) && pkg.getAnnotation(Audience.class) != null) {
                validate(pkg.getAnnotation(Audience.class), "package " + pkg.getName(), problems);
                if (handlers.stream().noneMatch(handler -> handler.type().getPackageName()
                        .equals(pkg.getName()))) {
                    misplaced("package " + pkg.getName() + " has no owned handler", problems);
                }
            }
        }
        if (names.stream().allMatch(AudienceSettings::validName)
                && !module.audiences().equals(names)) {
            problems.add(new Diagnostic(TopolithCode.TL0060, "module '" + module.id()
                    + "' descriptor audiences " + module.audiences() + " differ from class audiences " + names + ".",
                    "Rebuild the module descriptor from its handlers."));
        }
    }

    private static boolean sameHandler(Method declaration, Handler handler) {
        return declaration.getName().equals(handler.method().getName())
                && Arrays.equals(declaration.getParameterTypes(), handler.method().getParameterTypes())
                && declaration.getDeclaringClass().isAssignableFrom(handler.type());
    }

    static Audience effectiveAudience(Class<?> type, Method method) {
        Audience audience = method.getDeclaredAnnotation(Audience.class);
        if (audience == null) {
            audience = methodAudience(type, method, new HashSet<>());
        }
        if (audience == null) {
            audience = type.getDeclaredAnnotation(Audience.class);
        }
        return audience != null ? audience : type.getPackage().getAnnotation(Audience.class);
    }

    private static Audience methodAudience(Class<?> type, Method method, Set<Class<?>> seen) {
        if (type == null || !seen.add(type)) {
            return null;
        }
        try {
            Audience own = type.getDeclaredMethod(method.getName(), method.getParameterTypes())
                    .getDeclaredAnnotation(Audience.class);
            if (own != null) {
                return own;
            }
        } catch (NoSuchMethodException ignored) {
            // Continue through the controller's hierarchy.
        }
        for (Class<?> iface : type.getInterfaces()) {
            Audience inherited = methodAudience(iface, method, seen);
            if (inherited != null) {
                return inherited;
            }
        }
        return methodAudience(type.getSuperclass(), method, seen);
    }

    private static boolean mapped(Class<?> type, Method method, Set<Class<?>> seen) {
        if (type == null || !seen.add(type)) {
            return false;
        }
        try {
            if (MergedAnnotations.from(type.getDeclaredMethod(method.getName(), method.getParameterTypes()),
                    MergedAnnotations.SearchStrategy.TYPE_HIERARCHY).isPresent(MAPPING)) {
                return true;
            }
        } catch (NoSuchMethodException ignored) {
            // Continue through the controller's hierarchy.
        }
        for (Class<?> iface : type.getInterfaces()) {
            if (mapped(iface, method, seen)) {
                return true;
            }
        }
        return mapped(type.getSuperclass(), method, seen);
    }

    static List<Class<?>> classes(ModuleDescriptor module, TopologyResolver.Resolution resolution,
            ClassLoader loader) {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(loader);
        CachingMetadataReaderFactory readers = new CachingMetadataReaderFactory(resolver);
        List<Class<?>> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            String path = module.packageName().replace('.', '/');
            String descriptorRoot = DescriptorDiscovery.root(module.source(), DescriptorDiscovery.MODULES);
            Resource[] resources;
            try {
                resources = resolver.getResources(descriptorRoot + path + "/**/*.class");
            } catch (FileNotFoundException e) {
                if (!resolver.getResource(descriptorRoot + path + "/").exists()) return result;
                throw e;
            }
            for (Resource resource : resources) {
                AnnotationMetadata metadata = readers.getMetadataReader(resource).getAnnotationMetadata();
                String name = metadata.getClassName();
                if (seen.add(name)
                        && resolution.topology().ownerOfClass(name).orElse("").equals(module.id())
                        && relevant(metadata, readers, new HashSet<>())) {
                    Class<?> type = ModuleBeans.load(name, loader);
                    try {
                        if (type != null && !type.isAnonymousClass() && !type.isLocalClass()) {
                            type.getDeclaredMethods();
                            ReflectionUtils.getUniqueDeclaredMethods(type);
                            result.add(type);
                        }
                    } catch (LinkageError ignored) {
                        // A class with absent dependencies cannot be a handler bean.
                    } catch (IllegalStateException e) {
                        if (!(e.getCause() instanceof LinkageError)) {
                            throw e;
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read audience declarations in " + module.packageName(), e);
        }
        return result;
    }

    private static boolean relevant(AnnotationMetadata metadata, CachingMetadataReaderFactory readers,
            Set<String> seen) throws IOException {
        if (!seen.add(metadata.getClassName())) {
            return false;
        }
        if (metadata.hasAnnotation(Audience.class.getName())
                || !metadata.getAnnotatedMethods(Audience.class.getName()).isEmpty()
                || metadata.hasAnnotation(CONTROLLER) || metadata.hasMetaAnnotation(CONTROLLER)) {
            return true;
        }
        List<String> parents = new ArrayList<>(List.of(metadata.getInterfaceNames()));
        if (metadata.getSuperClassName() != null) {
            parents.add(metadata.getSuperClassName());
        }
        for (String parent : parents) {
            try {
                if (relevant(readers.getMetadataReader(parent).getAnnotationMetadata(), readers, seen)) {
                    return true;
                }
            } catch (IOException ignored) {
                // An optional supertype may be absent.
            }
        }
        return false;
    }

    private static void validate(Audience audience, String where, List<Diagnostic> problems) {
        for (String name : audience.value()) {
            if (!AudienceSettings.validName(name)) {
                misplaced(where + " has invalid audience name '" + name + "'", problems);
            }
        }
    }

    static void misplaced(String message, List<Diagnostic> problems) {
        problems.add(new Diagnostic(TopolithCode.TL0050, message + ".",
                "Use valid audience names on owned handlers, controller classes or controller packages."));
    }
}
