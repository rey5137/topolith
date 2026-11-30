package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Re-registers host-detected audience handlers after MVC has created their complete mapping. */
final class AudienceRoutes {
    private AudienceRoutes() {
    }

    static void remap(RequestMappingHandlerMapping mapping, TopologyResolver.Resolution resolution,
            ListedContractRoutes routes, RouteCoverageCheck coverage, ClassLoader loader) {
        List<Map.Entry<RequestMappingInfo, HandlerMethod>> audience = new ArrayList<>();
        for (var entry : new ArrayList<>(mapping.getHandlerMethods().entrySet())) {
            HandlerMethod handler = entry.getValue();
            String owner = routes.internalOwner(resolution.topology(), handler);
            if (owner == null) {
                continue;
            }
            Audience annotation = AudienceClasses.effectiveAudience(ClassUtils.getUserClass(handler.getBeanType()),
                    handler.getMethod());
            boolean contract = HandlerClassificationCheck.isContract(handler, owner, resolution, loader);
            if (annotation != null && annotation.value().length > 0 && !contract) {
                routes.classify(handler, new HandlerClassification(HandlerClassification.Kind.AUDIENCE, owner,
                        Set.copyOf(Arrays.asList(annotation.value()))));
                audience.add(entry);
                coverage.unexposed(handler);
                mapping.unregisterMapping(entry.getKey());
            } else if (!resolution.exposed().contains(owner)) {
                coverage.unexposed(handler);
                mapping.unregisterMapping(entry.getKey());
            }
        }
        Map<String, HandlerMethod> known = new HashMap<>();
        mapping.getHandlerMethods().forEach((info, handler) ->
                known.put(ListedContractRoutes.normalized(info), handler));
        for (var entry : audience) {
            HandlerMethod handler = entry.getValue();
            HandlerClassification classification = routes.classification(handler);
            String owner = classification.owner();
            for (String name : classification.audiences()) {
                String prefix = resolution.audiences().get(name);
                if (prefix == null) {
                    continue;
                }
                String base = AudienceSettings.stripSlash(prefix) + "/" + owner;
                String[] paths = entry.getKey().getPatternValues().stream().map(path -> {
                    String original = path;
                    if (resolution.exposed().contains(owner) && (path.equals("/" + owner)
                            || path.startsWith("/" + owner + "/"))) {
                        original = path.substring(owner.length() + 1);
                    }
                    return base + (original.isEmpty() || original.startsWith("/") ? original : "/" + original);
                }).toArray(String[]::new);
                RequestMappingInfo info = entry.getKey().mutate().paths(paths).build();
                HandlerMethod previous = known.putIfAbsent(ListedContractRoutes.normalized(info), handler);
                if (previous != null) {
                    throw clash(info, handler, previous);
                }
                try {
                    mapping.registerMapping(info, handler.getBean(), handler.getMethod());
                } catch (IllegalStateException e) {
                    throw clash(info, handler, e.getMessage());
                }
            }
        }
    }

    private static TopolithException clash(RequestMappingInfo info, HandlerMethod handler, Object previous) {
        return new TopolithException(new Diagnostic(TopolithCode.TL0048,
                "route " + info + " for " + handler + " clashes with " + previous + ".",
                "Give the handlers distinct mappings."));
    }
}
