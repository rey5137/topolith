package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.KotlinDetector;
import org.springframework.core.ReactiveAdapterRegistry;
import org.springframework.core.ResolvableType;
import org.springframework.http.HttpEntity;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.ControllerAdviceBean;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

/** Classifies handlers once and reports the audience-specific startup diagnostics, TL0062 included. */
final class HandlerClassificationCheck {
    private static final Logger LOG = LoggerFactory.getLogger(HandlerClassificationCheck.class);

    private HandlerClassificationCheck() {
    }

    static void check(ListableBeanFactory beans, TopologyResolver.Resolution resolution, List<HandlerMethod> handlers,
            ListedContractRoutes routes, AudienceCheck.Ownership ownership, List<Diagnostic> problems) {
        ClassLoader loader = beans instanceof ConfigurableListableBeanFactory factory
                ? factory.getBeanClassLoader() : ClassUtils.getDefaultClassLoader();
        List<ControllerAdviceBean> advice = ControllerAdviceBean.findAnnotatedBeans(beans);
        Map<Class<?>, Set<HandlerClassification.Kind>> kinds = new HashMap<>();
        for (HandlerMethod handler : new HashSet<>(handlers)) {
            Class<?> type = ClassUtils.getUserClass(handler.getBeanType());
            String owner = resolution.topology().internal().stream()
                    .filter(id -> ownership.owned(handler, id, resolution)).findFirst().orElse(null);
            Audience annotation = AudienceClasses.effectiveAudience(type, handler.getMethod());
            Set<String> audiences = annotation == null ? Set.of() : Set.copyOf(Arrays.asList(annotation.value()));
            boolean contract = owner != null && (routes.owner(handler) != null
                    || isContract(handler, owner, resolution, loader));
            HandlerClassification.Kind kind = owner == null ? HandlerClassification.Kind.HOST
                    : contract ? HandlerClassification.Kind.CONTRACT
                    : !audiences.isEmpty() ? HandlerClassification.Kind.AUDIENCE
                    : HandlerClassification.Kind.PLAIN_MODULE;
            routes.classify(handler, new HandlerClassification(kind, owner, audiences));
            if (contract && !audiences.isEmpty()) {
                problems.add(new Diagnostic(TopolithCode.TL0049, "contract handler " + handler
                        + " has audiences " + new TreeSet<>(audiences) + ".",
                        "Opt the contract method out with @Audience({}) or move the audience declaration."));
            }
            if (kind == HandlerClassification.Kind.AUDIENCE) {
                inProcessAsync(handler, owner, audiences, resolution, loader, problems);
            }
            kinds.computeIfAbsent(type, ignored -> new HashSet<>()).add(kind);
            if (kind == HandlerClassification.Kind.AUDIENCE && !handles(type, advice)) {
                LOG.warn("{}", new Diagnostic(TopolithCode.TL0061, "audiences " + new TreeSet<>(audiences)
                        + " on handler " + handler + " have no ModuleUnavailableException handler.",
                        "Handle the exception in the controller or applicable controller advice."));
            }
        }
        kinds.forEach((type, values) -> {
            if (values.contains(HandlerClassification.Kind.CONTRACT)
                    && values.contains(HandlerClassification.Kind.AUDIENCE)
                    && new ExceptionHandlerMethodResolver(type).hasExceptionMappings()) {
                LOG.warn("{}", new Diagnostic(TopolithCode.TL0051, "mixed controller " + type.getName()
                        + " declares an @ExceptionHandler.", "Use scoped advice or split the controller."));
            }
        });
    }

    /**
     * TL0062 (D-157): an audience handler of an internal module that a gateway route reaches in-process must not
     * return an asynchronous result, which a forward cannot wait for.
     */
    private static void inProcessAsync(HandlerMethod handler, String owner, Set<String> audiences,
            TopologyResolver.Resolution resolution, ClassLoader loader, List<Diagnostic> problems) {
        String async = asyncReturn(handler.getMethod(), loader);
        if (async == null) {
            return;
        }
        resolution.gatewayRoutes().stream().filter(route -> route.mode() == Mode.INTERNAL
                && route.module().equals(owner) && audiences.contains(route.audience())).findFirst()
                .ifPresent(route -> problems.add(new Diagnostic(TopolithCode.TL0062, "audience handler " + handler
                        + " returns " + async + ", but gateway audience '" + route.audience() + "' reaches it "
                        + "in-process at " + route.clientPrefix() + ", where asynchronous processing cannot be "
                        + "waited for.", "Return a synchronous result, or run module '" + owner + "' as loopback.")));
    }

    /**
     * The asynchronous type {@code method} returns, itself or in a {@code ResponseEntity}, as Spring MVC handles it:
     * {@code Callable}, {@code CompletionStage}, {@code DeferredResult}, {@code WebAsyncTask},
     * {@code ResponseBodyEmitter} (with {@code SseEmitter}), {@code StreamingResponseBody}, a reactive type or a
     * Kotlin {@code suspend} function's result; {@code null} for any other.
     */
    static String asyncReturn(Method method, ClassLoader loader) {
        if (KotlinDetector.isSuspendingFunction(method)) {
            return "a Kotlin suspend result";
        }
        ResolvableType type = ResolvableType.forMethodReturnType(method);
        if (HttpEntity.class.isAssignableFrom(type.toClass())) {
            type = type.as(HttpEntity.class).getGeneric(0);
        }
        Class<?> raw = type.toClass();
        for (String name : ASYNC) {
            Class<?> async = ClassUtils.isPresent(name, loader) ? ClassUtils.resolveClassName(name, loader) : null;
            if (async != null && async.isAssignableFrom(raw)) {
                return raw.getName();
            }
        }
        return raw != Object.class && ReactiveAdapterRegistry.getSharedInstance().getAdapter(raw) != null
                ? raw.getName() : null;
    }

    private static final List<String> ASYNC = List.of("java.util.concurrent.Callable",
            "java.util.concurrent.CompletionStage", "org.springframework.web.context.request.async.DeferredResult",
            "org.springframework.web.context.request.async.WebAsyncTask",
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter",
            "org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody");

    static boolean isContract(HandlerMethod handler, String owner, TopologyResolver.Resolution resolution,
            ClassLoader loader) {
        for (String name : resolution.contracts().getOrDefault(owner, Set.of())) {
            Class<?> contract = ModuleBeans.load(name, loader);
            if (contract != null && contract.isInterface()) {
                for (Method method : contract.getMethods()) {
                    if (RouteCoverageCheck.served(method, contract, List.of(handler))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean handles(Class<?> type, List<ControllerAdviceBean> advice) {
        if (new ExceptionHandlerMethodResolver(type).resolveMethodByExceptionType(ModuleUnavailableException.class)
                != null) {
            return true;
        }
        return advice.stream().anyMatch(bean -> bean.isApplicableToBeanType(type) && bean.getBeanType() != null
                && new ExceptionHandlerMethodResolver(bean.getBeanType())
                        .resolveMethodByExceptionType(ModuleUnavailableException.class) != null);
    }
}
