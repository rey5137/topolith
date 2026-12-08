package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.support.SpringFactoriesLoader;

/** Loads module configuration for Topolith's context runner helpers. */
@Incubating
public interface RunnerModuleConfiguration extends ApplicationContextInitializer<ConfigurableApplicationContext> {
    static void prepare(ConfigurableApplicationContext context) {
        var loader = SpringFactoriesLoader.forDefaultResourceLocation(RunnerModuleConfiguration.class.getClassLoader());
        var initializers = loader.load(RunnerModuleConfiguration.class);
        if (initializers.size() != 1) {
            throw new IllegalStateException("Expected one Topolith module configuration initializer for runners");
        }
        initializers.getFirst().initialize(context);
    }
}
