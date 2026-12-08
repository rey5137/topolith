package io.github.rey5137.topolith.spring.test;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Makes test mode declarations visible during module configuration selection. */
final class TopolithTestModeEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    @Override
    public int getOrder() {
        // The topology post-processor selects module configuration at LOWEST_PRECEDENCE.
        return LOWEST_PRECEDENCE - 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        // SpringBootContextLoader sets the main application class to the test class.
        var modes = TopolithContextCustomizerFactory.declaredModes(application.getMainApplicationClass());
        if (modes.isEmpty()) { return; }
        Map<String, Object> properties = new LinkedHashMap<>();
        modes.forEach((id, mode) -> properties.put(ModeProperties.key(id, "mode"), mode.id()));
        // The context customizer replaces this source when it adds context-owned mock server URLs.
        environment.getPropertySources().addFirst(new MapPropertySource(TopolithContextCustomizerFactory.SOURCE,
                properties));
    }
}
