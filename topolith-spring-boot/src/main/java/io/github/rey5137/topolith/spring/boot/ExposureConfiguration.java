package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.spring.boot.internal.ContractRouteOwner;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.util.ClassUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Decides which routes of the internal modules a servlet host serves (D-44): the handlers of an exposed or loopback
 * module (D-76) are mapped under its fixed {@code /<id>} prefix, those of every other internal module are not mapped at
 * all, and every contract method of an exposed or loopback module must have such a route (D-126). Imported by
 * the topology selector only when a module is internal and {@code DispatcherServlet} is present (INV-2). It is
 * ordered first, because the first path prefix whose predicate matches wins and a host's own prefix must not take
 * an exposed module's handlers from {@code /<id>}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Order(Ordered.HIGHEST_PRECEDENCE)
class ExposureConfiguration implements WebMvcConfigurer, ContractRouteOwner {
    private final Topology topology;
    private final Set<String> exposed;
    private final Map<String, String> audiences;
    private final ContextRoute context;
    private final ListedContractRoutes routes;
    private final UnauthenticatedRelay relayWarning;

    ExposureConfiguration(TopologyResolver.Resolution resolution, ObjectProvider<ContextPropagation> context,
            ListedContractRoutes routes, ConfigurableBeanFactory beans) {
        this.topology = resolution.topology();
        this.exposed = resolution.exposed();
        this.audiences = resolution.audiences();
        this.routes = routes;
        ContextPropagation propagation = context.getIfAvailable();
        this.context = propagation == null || exposed.isEmpty() ? null : new ContextRoute(propagation);
        this.relayWarning = !exposed.isEmpty() && ClassUtils.isPresent(
                "org.springframework.security.core.context.SecurityContextHolder", beans.getBeanClassLoader())
                ? new UnauthenticatedRelay() : null;
    }

    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        for (String id : exposed) {
            configurer.addPathPrefix("/" + id, type -> id.equals(ModuleHandlers.internalOwner(topology, type)));
        }
    }

    @Override
    public String exposedModule(HandlerMethod handler) {
        HandlerClassification classification = routes.classification(handler);
        return classification != null && classification.kind() == HandlerClassification.Kind.CONTRACT
                && exposed.contains(classification.owner()) ? classification.owner() : null;
    }

    /**
     * Marks each request to a module route with its handler, for the call observation (D-86), and makes the caller's
     * MDC values and tenant current around it (R-EXT-12).
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        InterceptorRegistration registration = registry.addInterceptor(new AsyncHandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
                    throws IOException {
                if (handler instanceof HandlerMethod method) {
                    HandlerClassification classification = routes.classification(method);
                    if (classification != null && classification.kind() == HandlerClassification.Kind.AUDIENCE) {
                        Object matched = request.getAttribute(
                                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                        String path = matched == null ? "" : matched.toString();
                        audiences.forEach((name, prefix) -> {
                            String base = AudienceSettings.stripSlash(prefix);
                            if (classification.audiences().contains(name)
                                    && (path.equals(base) || path.startsWith(base + "/"))) {
                                request.setAttribute(Audience.REQUEST_ATTRIBUTE, name);
                            }
                        });
                    }
                    String owner = routes.internalOwner(topology, method);
                    if (owner != null && exposed.contains(owner) && routes.contractWire(method)) {
                        if (relayWarning != null) {
                            relayWarning.check(request, owner);
                        }
                        RouteMark.mark(request, method, routes.owner(method) != null);
                        if (context != null && !context.open(request, response, owner)) {
                            return false;
                        }
                        response.setHeader("Topolith-Module", owner);
                        return true;
                    }
                }
                return true;
            }

            /** The container thread goes back to its pool now; the async dispatch opens again (R-EXT-12). */
            @Override
            public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                    Object handler) {
                if (context != null && handler instanceof HandlerMethod method && routes.contractWire(method)) {
                    context.close(request);
                }
            }

            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                    Exception failure) {
                if (context != null && handler instanceof HandlerMethod method && routes.contractWire(method)) {
                    context.close(request);
                }
            }
        });
        // Before a host's own interceptors, so they see the sent MDC and tenant (R-EXT-12).
        registration.order(Ordered.HIGHEST_PRECEDENCE);
    }

    @Bean
    static ExposedEndpoints topolithExposedEndpoints(TopologyResolver.Resolution resolution) {
        return new ExposedEndpoints(resolution.exposed());
    }

    @Bean
    static BeanPostProcessor topolithUnexposedRoutes(BeanFactory beanFactory) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof RequestMappingHandlerMapping mapping) {
                    TopologyResolver.Resolution resolution = beanFactory.getBean(TopologyResolver.RESOLUTION_BEAN,
                            TopologyResolver.Resolution.class);
                    if (!resolution.audiences().isEmpty()) {
                        AudienceRoutes.remap(mapping, resolution, beanFactory.getBean(ListedContractRoutes.class),
                                beanFactory.getBean(RouteCoverageCheck.class),
                                ((ConfigurableBeanFactory) beanFactory).getBeanClassLoader());
                        return bean;
                    }
                    new ArrayList<>(mapping.getHandlerMethods().entrySet()).forEach(entry -> {
                        String owner = beanFactory.getBean(ListedContractRoutes.class)
                                .internalOwner(resolution.topology(), entry.getValue());
                        if (owner != null && !resolution.exposed().contains(owner)) {
                            beanFactory.getBean(RouteCoverageCheck.class).unexposed(entry.getValue());
                            mapping.unregisterMapping(entry.getKey());
                        }
                    });
                }
                return bean;
            }
        };
    }

    @Bean
    static BeanPostProcessor topolithListedRouteReturnValues(ListedContractRoutes routes) {
        return new ListedRouteReturnValues(routes);
    }

    @Bean
    static ListedRouteHints topolithListedRouteHints() {
        return new ListedRouteHints();
    }

    /** The matcher bean, only when Spring Security's web module is present (INV-7). */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.security.web.util.matcher.RequestMatcher")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class AudienceSecurityMatcher {
        @Bean
        static BeanFactoryPostProcessor topolithAudienceMatchers() {
            return factory -> {
                if (AotDetector.useGeneratedArtifacts()) {
                    return; // The generated initializer already registered the matcher definitions.
                }
                var resolution = factory.getBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class);
                var registry = (BeanDefinitionRegistry) factory;
                resolution.audiences().forEach((name, path) -> {
                    String beanName = "topolithAudienceRequestMatcher." + name;
                    if (registry.containsBeanDefinition(beanName)) {
                        return;
                    }
                    var definition = new RootBeanDefinition(AudienceRequestMatcher.class);
                    definition.getConstructorArgumentValues().addIndexedArgumentValue(0, name);
                    definition.getConstructorArgumentValues().addIndexedArgumentValue(1, path);
                    registry.registerBeanDefinition(beanName, definition);
                });
                // One matcher per serving audience; none for a disabled gateway or all-none modules (INV-2).
                Map<String, List<String>> clients = new TreeMap<>();
                resolution.gatewayRoutes().stream().filter(GatewayRoute::served).forEach(route ->
                        clients.computeIfAbsent(route.audience(), key -> new ArrayList<>())
                                .add(route.clientPrefix()));
                clients.forEach((name, prefixes) -> {
                    String beanName = "topolithAudienceGatewayRequestMatcher." + name;
                    if (registry.containsBeanDefinition(beanName)) {
                        return;
                    }
                    var definition = new RootBeanDefinition(AudienceRequestMatcher.class);
                    definition.getConstructorArgumentValues().addIndexedArgumentValue(0, name);
                    definition.getConstructorArgumentValues().addIndexedArgumentValue(1, List.copyOf(prefixes),
                            "java.util.List");
                    registry.registerBeanDefinition(beanName, definition);
                });
            };
        }

    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.security.web.util.matcher.RequestMatcher")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class SecurityMatcher {
        @Bean
        ExposedRequestMatcher topolithExposedRequestMatcher(ExposedEndpoints endpoints) {
            return new ExposedRequestMatcher(endpoints);
        }
    }
}
