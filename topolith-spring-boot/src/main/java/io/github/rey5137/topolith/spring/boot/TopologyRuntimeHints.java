package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology.ModuleConfig;
import org.springframework.aop.SpringProxy;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.DecoratingProxy;
import org.springframework.core.GenericTypeResolver;
import org.springframework.util.ClassUtils;

/** Module-dependent hints belong to the resolved AOT contribution, never a static registrar (AC-AOT-09..14). */
final class TopologyRuntimeHints {
    private static final String PROBLEM_DETAIL = "org.springframework.http.ProblemDetail";
    private static final String REST_CLIENT_BUILDER = "org.springframework.web.client.RestClient$Builder";

    private TopologyRuntimeHints() {
    }

    static void moduleConfiguration(RuntimeHints hints, ModuleConfig config) {
        hints.resources().registerPattern(NativeModuleConfiguration.MANIFEST);
        config.candidates().values().forEach(paths -> paths.forEach(hints.resources()::registerPattern));
    }

    static void register(RuntimeHints hints, ClassLoader loader, TopologyResolver.Resolution resolution,
            DescriptorDiscovery.Found found, ConfigurableListableBeanFactory factory) {
        if (loader.getResource(TopologyEnvironmentPostProcessor.RESOURCE) != null) {
            hints.resources().registerPattern(TopologyEnvironmentPostProcessor.RESOURCE);
        }
        Set<String> active = new TreeSet<>(resolution.topology().known());
        active.removeIf(id -> resolution.topology().mode(id) == Mode.NONE);
        if (active.isEmpty()) {
            return;
        }
        boolean clients = active.stream().anyMatch(id -> resolution.topology().mode(id) == Mode.EXTERNAL
                || resolution.topology().mode(id) == Mode.LOOPBACK);
        if (clients && ClassUtils.isPresent(REST_CLIENT_BUILDER, loader)) {
            Class<?> builder = ClassUtils.resolveClassName(REST_CLIENT_BUILDER, loader);
            hints.proxies().registerJdkProxy(builder);
            // the customizer guard forwards each call to the real builder with Method.invoke
            hints.reflection().registerType(builder, MemberCategory.INVOKE_PUBLIC_METHODS);
        }
        BindingReflectionHintsRegistrar binding = new BindingReflectionHintsRegistrar();
        binding.registerReflectionHints(hints.reflection(), ModuleUnavailableException.class);
        if (ClassUtils.isPresent(PROBLEM_DETAIL, loader)) {
            binding.registerReflectionHints(hints.reflection(), ClassUtils.resolveClassName(PROBLEM_DETAIL, loader));
        }
        for (Class<?> type : List.of(IllegalArgumentException.class, IllegalStateException.class,
                UnsupportedOperationException.class)) {
            exception(hints, binding, type);
        }
        Set<String> apiPackages = new TreeSet<>();
        Set<String> events = new TreeSet<>();
        found.modules().stream().filter(module -> active.contains(module.id())).forEach(module -> {
            hints.resources().registerPattern(DescriptorDiscovery.MODULES + module.id() + ".properties");
            hints.resources().registerPattern(ModuleMigrations.path(module.id()) + "/**");
            apiPackages.addAll(module.apiPackages());
            events.addAll(module.publishes());
        });
        found.apis().stream().filter(api -> active.contains(api.id())).forEach(api -> {
            hints.resources().registerPattern(DescriptorDiscovery.APIS + api.id() + ".properties");
            apiPackages.addAll(api.apiPackages());
            events.addAll(api.publishes());
        });
        for (String name : events) {
            binding.registerReflectionHints(hints.reflection(), ClassUtils.resolveClassName(name, loader));
        }
        for (String id : active) {
            for (String name : resolution.contracts().getOrDefault(id, Set.of())) {
                Class<?> contract = ClassUtils.resolveClassName(name, loader);
                // loaded by name and reflected on at runtime; JDK proxies forward to providers with Method.invoke
                invocable(hints, contract);
                hints.proxies().registerJdkProxy(contract, SpringProxy.class, Advised.class, DecoratingProxy.class);
                if (resolution.topology().internal().contains(id)) {
                    providerProxies(hints, factory, resolution, id, contract);
                }
                for (Method method : contract.getMethods()) {
                    if (Modifier.isStatic(method.getModifiers()) || method.getDeclaringClass() == Object.class) {
                        continue;
                    }
                    binding.registerReflectionHints(hints.reflection(),
                            GenericTypeResolver.resolveType(method.getGenericReturnType(), contract));
                    for (Type parameter : method.getGenericParameterTypes()) {
                        binding.registerReflectionHints(hints.reflection(),
                                GenericTypeResolver.resolveType(parameter, contract));
                    }
                    for (Class<?> thrown : method.getExceptionTypes()) {
                        exception(hints, binding, thrown);
                    }
                }
            }
        }
        resolution.httpInterfaces().forEach((id, mapped) -> {
            if (active.contains(id)) {
                // an unloadable mapping is reported by the HTTP service registration, not here
                mapped.values().stream().filter(name -> ClassUtils.isPresent(name, loader))
                        .forEach(name -> invocable(hints, ClassUtils.resolveClassName(name, loader)));
            }
        });
        for (String name : ContractExceptions.exceptionTypes(apiPackages, loader)) {
            exception(hints, binding, ClassUtils.resolveClassName(name, loader));
        }
    }

    private static void providerProxies(RuntimeHints hints, ConfigurableListableBeanFactory factory,
            TopologyResolver.Resolution resolution, String module, Class<?> contract) {
        for (String name : factory.getBeanNamesForType(contract, true, false)) {
            Class<?> type = factory.getType(name, false);
            if (type == null || !Modifier.isFinal(type.getModifiers())) {
                continue;
            }
            String owner = factory.containsBeanDefinition(name)
                    ? ModuleBeans.owner(factory.getBeanDefinition(name), resolution)
                            .filter(resolution.topology().internal()::contains).orElse(null) : null;
            if (owner == null) {
                owner = ModuleHandlers.internalOwner(resolution.topology(), type);
            }
            if (module.equals(owner)) {
                // ProxyFactory(bean) includes every implemented interface, in ClassUtils traversal order.
                hints.proxies().registerJdkProxy(AopProxyUtils.completeJdkProxyInterfaces(
                        ClassUtils.getAllInterfacesForClass(type)));
            }
        }
    }

    /** A proxy hands its handler the declaring interface's method, so every interface in the hierarchy is hinted. */
    private static void invocable(RuntimeHints hints, Class<?> type) {
        hints.reflection().registerType(type, MemberCategory.INVOKE_PUBLIC_METHODS);
        for (Class<?> parent : type.getInterfaces()) {
            invocable(hints, parent);
        }
    }

    private static void exception(RuntimeHints hints, BindingReflectionHintsRegistrar binding, Class<?> type) {
        binding.registerReflectionHints(hints.reflection(), type);
        // ContractCallTranslator tries the public message constructor, then the public no-arg constructor.
        for (Class<?>[] parameters : List.<Class<?>[]>of(new Class<?>[]{String.class}, new Class<?>[0])) {
            try {
                hints.reflection().registerConstructor(type.getConstructor(parameters), ExecutableMode.INVOKE);
            } catch (NoSuchMethodException absent) {
                // A declared base type may be abstract; only constructors actually used by the decoder are needed.
            }
        }
    }
}
