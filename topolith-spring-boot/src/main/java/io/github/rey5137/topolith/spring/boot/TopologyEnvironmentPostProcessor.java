package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.CodeSource;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceInfo;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.OriginLookup;
import org.springframework.boot.origin.OriginTrackedResource;
import org.springframework.boot.origin.PropertySourceOrigin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.NativeDetector;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.util.PlaceholderResolutionException;
import org.springframework.util.ResourceUtils;

/** Loads generated topology before topology resolution (R-TOPO-04). */
final class TopologyEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    static final String RESOURCE = "META-INF/topolith/topology.properties";
    static final String SOURCE_NAME = "topolithGeneratedTopology";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        MutablePropertySources sources = environment.getPropertySources();
        boolean nativeImage = NativeDetector.inNativeImage();
        URL resource = ownedResource(application, nativeImage);
        PropertySource<?> existing = sources.get(SOURCE_NAME);
        GeneratedSource generated = null;
        if (resource != null) {
            generated = existing instanceof GeneratedSource previous
                    && previous.location.equals(resource.toExternalForm()) ? previous : load(resource);
        }
        if (generated == null) {
            sources.remove(SOURCE_NAME);
        } else if (sources.contains(DefaultPropertiesPropertySource.NAME)) {
            sources.addBefore(DefaultPropertiesPropertySource.NAME, generated);
        } else {
            sources.addLast(generated);
        }
        checkPackaged(environment);
        if (!bootstrapEnvironment(environment)) {
            String mainRoot = nativeImage ? null
                    : classpathRoot(codeSourceLocation(application.getMainApplicationClass()));
            Set<String> hostRoots = nativeImage ? Set.of() : hostRoots(application, mainRoot);
            ModuleConfiguration.load(environment, application.getClassLoader(), hostRoots, mainRoot, nativeImage);
        }
    }

    static URL ownedResource(SpringApplication application, boolean nativeImage) {
        try {
            var resources = Collections.list(application.getClassLoader().getResources(RESOURCE));
            if (resources.isEmpty()) {
                return null;
            }
            Class<?> main = application.getMainApplicationClass();
            URL location = codeSourceLocation(main);
            if (resources.size() == 1) {
                URL resource = resources.getFirst();
                String protocol = resource.getProtocol();
                if (protocol.equals("file") || belongsTo(resource, location)
                        || (main == null && protocol.equals("jar"))
                        || (nativeImage && protocol.equals("resource"))) {
                    return resource;
                }
            }
            throw new TopolithException(new Diagnostic(TopolithCode.TL0091,
                    "Generated topology '" + RESOURCE + "' has origins "
                            + resources.stream().map(URL::toExternalForm).sorted().toList()
                            + (main == null ? " with no main application class."
                                    : " for main application " + main.getName() + " at " + location + "."),
                    "Keep one generated topology in the host application and remove the other copies."));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot enumerate generated topology " + RESOURCE, e);
        }
    }

    private static URL codeSourceLocation(Class<?> main) {
        CodeSource codeSource = main == null ? null : main.getProtectionDomain().getCodeSource();
        return codeSource == null ? null : codeSource.getLocation();
    }

    private static Set<String> hostRoots(SpringApplication application, String mainRoot) {
        Set<String> roots = new HashSet<>();
        roots.add(mainRoot);
        // SpringBootContextLoader sets the main class to the test class and keeps the application as a source.
        for (Object source : application.getAllSources()) {
            if (source instanceof Class<?> type
                    && MergedAnnotations.from(type, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY)
                            .isPresent(SpringBootConfiguration.class)) {
                roots.add(classpathRoot(codeSourceLocation(type)));
            }
        }
        roots.remove(null);
        return roots;
    }

    private static String classpathRoot(URL location) {
        if (location == null) {
            return null;
        }
        String root = location.toExternalForm();
        // Boot's nested classpath URLs already point at a directory or jar root.
        return root.endsWith("/") ? root : "jar:" + root + "!/";
    }

    private static boolean belongsTo(URL resource, URL location) {
        String root = classpathRoot(location);
        String origin = resource.toExternalForm();
        return root != null && (origin.equals(root + RESOURCE)
                || isRepackagedArchiveRoot(DescriptorDiscovery.root(origin, RESOURCE), root));
    }

    static boolean isRepackagedArchiveRoot(String origin, String classesRoot) {
        // Repackaging keeps META-INF at the outer archive root when it moves the classes.
        String filePrefix = "jar:file:";
        int resourceSeparator = origin.length() - 2;
        if (classesRoot == null || !origin.startsWith(filePrefix) || !origin.endsWith("!/")
                || origin.indexOf("!/", filePrefix.length()) != resourceSeparator) {
            return false;
        }
        String nestedPrefix = "jar:nested:";
        boolean nested = classesRoot.startsWith(nestedPrefix);
        String prefix = nested ? nestedPrefix : filePrefix;
        if (!classesRoot.startsWith(prefix)) {
            return false;
        }
        int separator = classesRoot.indexOf(nested ? "/!" : "!/", prefix.length());
        if (separator < 0) {
            return false;
        }
        String entry = classesRoot.substring(separator + 2);
        String classesSuffix = nested ? "/classes/!/" : "/classes/";
        if (!entry.equals("BOOT-INF" + classesSuffix) && !entry.equals("WEB-INF" + classesSuffix)) {
            return false;
        }
        String archive = classesRoot.substring(prefix.length(), separator);
        String resourceArchive = origin.substring(filePrefix.length(), resourceSeparator);
        if (archive.equals(resourceArchive)) {
            return true;
        }
        try {
            var hostFile = ResourceUtils.toURI("file:" + archive);
            var resourceFile = ResourceUtils.toURI("file:" + resourceArchive);
            return hostFile.getPath() != null && hostFile.getPath().equals(resourceFile.getPath())
                    && Objects.equals(hostFile.getAuthority(), resourceFile.getAuthority())
                    && Objects.equals(hostFile.getQuery(), resourceFile.getQuery())
                    && Objects.equals(hostFile.getFragment(), resourceFile.getFragment());
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static GeneratedSource load(URL url) {
        Resource resource = new UrlResource(url);
        try {
            var loaded = new PropertiesPropertySourceLoader().load(SOURCE_NAME, resource);
            return loaded.isEmpty() ? null
                    : new GeneratedSource(url, (OriginTrackedMapPropertySource) loaded.getFirst());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load generated topology '" + RESOURCE + "' from " + resource, e);
        }
    }

    private static boolean bootstrapEnvironment(ConfigurableEnvironment environment) {
        // Spring Cloud creates a dedicated environment for bootstrap before the host's ConfigData is available.
        var bootstrap = environment.getPropertySources().get("bootstrap");
        return bootstrap != null && bootstrap.containsProperty("spring.config.name") && environment.getClass()
                .getName().startsWith("org.springframework.cloud.bootstrap.BootstrapApplicationListener$");
    }

    static void checkPackaged(ConfigurableEnvironment environment) {
        if (bootstrapEnvironment(environment)) {
            return;
        }
        var sources = environment.getPropertySources();
        if (!(sources.get(SOURCE_NAME) instanceof GeneratedSource generated)) {
            return;
        }
        for (String key : generated.getPropertyNames()) {
            ConfigurationPropertyName name = ConfigurationPropertyName.of(key);
            ComparedValue expected = comparedValue(environment, key, generated.getProperty(key));
            if (expected == null) {
                continue;
            }
            for (PropertySource<?> source : environment.getPropertySources()) {
                if (source == generated || ConfigurationPropertySources.isAttachedConfigurationPropertySource(source)) {
                    continue;
                }
                ConfigurationPropertySource adapted = ConfigurationPropertySource.from(source);
                var property = adapted == null ? null : adapted.getConfigurationProperty(name);
                if (property != null && packaged(source, property.getOrigin())) {
                    ComparedValue actual = comparedValue(environment, key, property.getValue());
                    if (actual != null && expected.resolved() == actual.resolved()
                            && !equivalent(key, expected, actual)) {
                        throw new TopolithException(new Diagnostic(TopolithCode.TL0090,
                                "Packaged property '" + key + "' has value '" + actual.value() + "' from "
                                        + describe(source, property.getOrigin())
                                        + ", but generated topology has value '" + expected.value()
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

    private record ComparedValue(String value, boolean resolved) {
    }

    private static ComparedValue comparedValue(ConfigurableEnvironment environment, String key, Object value) {
        String text = value.toString();
        String resolved;
        try {
            try {
                resolved = environment.resolveRequiredPlaceholders(text);
            } catch (PlaceholderResolutionException e) {
                return new ComparedValue(environment.resolvePlaceholders(text), false);
            }
        } catch (RuntimeException e) {
            // There is no comparable text when even lenient resolution throws, for example on a cycle.
            return null;
        }
        if (key.startsWith(TopologyResolver.MODES + ".") && key.endsWith(".mode")) {
            resolved = Mode.parse(resolved).map(Mode::id).orElse(resolved);
        }
        return new ComparedValue(resolved, true);
    }

    private static boolean equivalent(String key, ComparedValue expected, ComparedValue actual) {
        if (!expected.resolved()) {
            return expected.value().equals(actual.value());
        }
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
            return Objects.equals(conversion.convert(expected.value(), type), conversion.convert(actual.value(), type));
        } catch (ConversionException e) {
            return false;
        }
    }

    private static String describe(PropertySource<?> source, Origin origin) {
        return "property source '" + source.getName() + "' (" + origin + ")";
    }

    private static final class GeneratedSource extends MapPropertySource
            implements OriginLookup<String>, PropertySourceInfo {
        private final String location;
        private final OriginTrackedMapPropertySource loaded;

        GeneratedSource(URL url, OriginTrackedMapPropertySource loaded) {
            super(SOURCE_NAME, loaded.getSource());
            this.location = url.toExternalForm();
            this.loaded = loaded;
        }

        @Override
        public Object getProperty(String name) {
            return loaded.getProperty(name);
        }

        @Override
        public Origin getOrigin(String name) {
            return loaded.getOrigin(name);
        }

        @Override
        public boolean isImmutable() {
            return loaded.isImmutable();
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
