package io.github.rey5137.topolith.spring.test;

import java.util.Set;

import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.ContractRouteOwner;
import io.github.rey5137.topolith.spring.boot.internal.CurrentModuleCall;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

final class StatementAttribution {
    private static final StackWalker STACK = StackWalker.getInstance();
    private final ConfigurableListableBeanFactory beans;
    private final boolean observations;
    private final boolean mvc;
    private final boolean transactions;

    StatementAttribution(ConfigurableListableBeanFactory beans) {
        this.beans = beans;
        ClassLoader loader = beans.getBeanClassLoader();
        observations = ClassUtils.isPresent("io.micrometer.observation.ObservationRegistry", loader);
        mvc = ClassUtils.isPresent("jakarta.servlet.http.HttpServletRequest", loader)
                && ClassUtils.isPresent("org.springframework.web.servlet.DispatcherServlet", loader);
        transactions = ClassUtils.isPresent(
                "org.springframework.transaction.support.TransactionSynchronizationManager", loader);
    }

    Attribution resolve(Topology topology) {
        Set<String> internal = topology.internal();
        String module = active(internal, observations ? CurrentModuleCall.module(beans) : null);
        if (module == null && mvc) module = active(internal, Mvc.module(beans));
        if (module == null && transactions) module = active(internal, Transactions.module(topology, beans));
        String selected = module;
        return STACK.walk(stream -> {
            String fallback = null;
            var frames = stream.iterator();
            while (frames.hasNext()) {
                var frame = frames.next();
                String type = frame.getClassName();
                if (ClassUtils.isCglibProxyClassName(type)) continue;
                String owner = active(internal, topology.ownerOfClass(type).orElse(null));
                if (owner != null && (selected == null || selected.equals(owner))) {
                    return new Attribution(owner, frame.toString());
                }
                if (fallback == null && applicationFrame(type)) fallback = frame.toString();
            }
            return new Attribution(selected, fallback == null ? "unknown" : fallback);
        });
    }

    private static String active(Set<String> internal, String module) {
        return module != null && internal.contains(module) ? module : null;
    }

    private static boolean applicationFrame(String type) {
        return !type.startsWith("io.github.rey5137.topolith.spring.")
                && !type.startsWith("org.springframework.") && !type.startsWith("org.hibernate.")
                && !type.startsWith("java.") && !type.startsWith("jdk.");
    }

    private static final class Transactions {
        private static String module(Topology topology, ConfigurableListableBeanFactory beans) {
            if (!TransactionSynchronizationManager.isActualTransactionActive()) return null;
            String name = TransactionSynchronizationManager.getCurrentTransactionName();
            int method = name == null ? -1 : name.lastIndexOf('.');
            if (method < 0) return null;
            String type = name.substring(0, method);
            return ClassUtils.isPresent(type, beans.getBeanClassLoader())
                    ? topology.ownerOfClass(type).orElse(null) : null;
        }
    }

    private static final class Mvc {
        private static String module(ConfigurableListableBeanFactory beans) {
            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
                return null;
            }
            // MVC matches the handler after removing the context and servlet mapping paths.
            Object handler = attributes.getRequest().getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
            if (!(handler instanceof HandlerMethod method)) return null;
            var routes = beans.getBeanProvider(ContractRouteOwner.class).getIfUnique();
            return routes == null ? null : routes.exposedModule(method);
        }
    }

    record Attribution(String module, String frame) { }
}
