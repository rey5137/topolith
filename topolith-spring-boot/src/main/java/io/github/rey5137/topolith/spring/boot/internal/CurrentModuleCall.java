package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.BeanFactory;

/** Looks up the current Topolith observation. Call only when Micrometer Observation is present. */
@Incubating
public final class CurrentModuleCall {
    private CurrentModuleCall() { }

    public static String module(BeanFactory beans) {
        var registry = beans.getBeanProvider(ObservationRegistry.class).getIfUnique();
        var current = registry == null ? null : registry.getCurrentObservation();
        return current != null && current.getContext() instanceof ModuleCallContext call ? call.moduleId() : null;
    }
}
