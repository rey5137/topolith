package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.context.ApplicationEvent;

/** Test support supplies a detached payload for each local listener (D-189). */
@Incubating
public interface EventValuePolicy {
    Object copy(ApplicationEvent event, Object payload);
}
