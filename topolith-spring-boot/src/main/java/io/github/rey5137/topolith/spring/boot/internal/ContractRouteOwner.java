package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.web.method.HandlerMethod;

/** Read-only access to Topolith's classification of a matched MVC handler. */
@Incubating
public interface ContractRouteOwner {
    String exposedModule(HandlerMethod handler);
}
