package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.OriginTrackedResource;
import org.springframework.boot.origin.PropertySourceOrigin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.Ordered;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/** Loads generated topology before topology resolution (R-TOPO-04). */
final class TopologyEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    static final String RESOURCE = "META-INF/topolith/topology.properties";
    static final String SOURCE_NAME = "topolithGeneratedTopology";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        MutablePropertySources sources = environment.getPropertySources();
        PropertySource<?> generated = sources.get(SOURCE_NAME);
        if (generated == null) {
            ClassPathResource resource = new ClassPathResource(RESOURCE, application.getClassLoader());
            if (!resource.exists()) {
                return;
            }
            try {
                var loaded = new PropertiesPropertySourceLoader().load(SOURCE_NAME, resource);
                if (loaded.isEmpty()) {
                    return;
                }
                generated = loaded.getFirst();
            } catch (IOException e) {
                throw new IllegalStateException("Cannot load generated topology from " + resource, e);
            }
        }
        if (sources.contains(DefaultPropertiesPropertySource.NAME)) {
            sources.addBefore(DefaultPropertiesPropertySource.NAME, generated);
        } else {
            sources.addLast(generated);
        }
        checkPackaged(environment, (EnumerablePropertySource<?>) generated);
    }

    private static void checkPackaged(ConfigurableEnvironment environment, EnumerablePropertySource<?> generated) {
        for (String key : generated.getPropertyNames()) {
            ConfigurationPropertyName name = ConfigurationPropertyName.of(key);
            String expected = resolved(environment, key, generated.getProperty(key));
            for (PropertySource<?> source : environment.getPropertySources()) {
                if (source == generated || ConfigurationPropertySources.isAttachedConfigurationPropertySource(source)) {
                    continue;
                }
                ConfigurationPropertySource adapted = ConfigurationPropertySource.from(source);
                var property = adapted == null ? null : adapted.getConfigurationProperty(name);
                if (property != null && packaged(source, property.getOrigin())) {
                    String actual = resolved(environment, key, property.getValue());
                    if (!equivalent(key, expected, actual)) {
                        throw new TopolithException(new Diagnostic(TopolithCode.TL0090,
                                "Packaged property '" + key + "' has value '" + actual + "' from "
                                        + describe(source, property.getOrigin())
                                        + ", but generated topology has value '" + expected
                                        + "' from " + describe(generated, PropertySourceOrigin.get(generated, key))
                                        + ".",
                                "Remove the packaged setting or regenerate topology so both values for '"
                                        + key + "' agree."));
                    }
                }
            }
        }
    }

    private static boolean packaged(PropertySource<?> source, Origin origin) {
        if (DefaultPropertiesPropertySource.hasMatchingName(source)) {
            return true;
        }
        while (origin instanceof PropertySourceOrigin property && property.getOrigin() != null) {
            origin = property.getOrigin();
        }
        if (!(origin instanceof TextResourceOrigin text)) {
            return false;
        }
        Resource resource = text.getResource();
        while (resource instanceof OriginTrackedResource tracked) {
            resource = tracked.getResource();
        }
        return resource instanceof ClassPathResource;
    }

    private static String resolved(ConfigurableEnvironment environment, String key, Object value) {
        String resolved = environment.resolvePlaceholders(value.toString());
        return key.startsWith(TopologyResolver.MODES + ".") && key.endsWith(".mode")
                ? Mode.parse(resolved).map(Mode::id).orElse(resolved) : resolved;
    }

    private static boolean equivalent(String key, String expected, String actual) {
        Class<?> type = String.class;
        if (key.startsWith(TopologyResolver.MODES + ".")) {
            if (key.endsWith(".expose.enabled")) {
                type = Boolean.class;
            } else if (key.endsWith(".remote.connect-timeout") || key.endsWith(".remote.read-timeout")) {
                type = Duration.class;
            }
        }
        var conversion = ApplicationConversionService.getSharedInstance();
        try {
            return Objects.equals(conversion.convert(expected, type), conversion.convert(actual, type));
        } catch (ConversionException e) {
            return false;
        }
    }

    private static String describe(PropertySource<?> source, Origin origin) {
        return "property source '" + source.getName() + "' (" + origin + ")";
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
