package io.github.rey5137.topolith.spring.boot;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.Identity;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.util.ResourceUtils;

/**
 * Finds the descriptors on the bean class loader, the one Boot reads its imports files with, so that both always agree
 * (also in a fat JAR). It needs the JARs to carry directory entries: {@code classpath*:} with a wildcard lists a JAR
 * directory, and a JAR written without directory entries shows no descriptor.
 */
final class DescriptorDiscovery {
    static final String MODULES = "META-INF/topolith/modules/";
    static final String APIS = "META-INF/topolith/apis/";
    static final String AUTO_CONFIGURATION_IMPORTS =
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";

    /**
     * What is on the classpath.
     *
     * @param importOwners auto-configuration class name to the id of the module that lists it in an
     *                     {@code AutoConfiguration.imports} file in the root of its own artifact (R-MODE-02)
     * @param rootOwners   the URL string of a classpath root that holds exactly one module descriptor to that module's
     *                     id (D-32 uses it to see a host migration location reach into a module's artifact)
     */
    record Found(List<ModuleDescriptor> modules, List<ApiDescriptor> apis, Map<String, String> importOwners,
            Map<String, String> rootOwners) {
    }

    private DescriptorDiscovery() {
    }

    static Found discover(ClassLoader loader) {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(loader);
        List<Diagnostic> problems = new ArrayList<>();
        Map<String, InputStream> moduleFiles = read(resolver, MODULES, problems);
        Map<String, InputStream> apiFiles = read(resolver, APIS, problems);
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
        List<ModuleDescriptor> modules = Descriptors.parseModules(moduleFiles);
        List<ApiDescriptor> apis = Descriptors.parseApis(apiFiles);
        Map<String, List<String>> idsByRoot = idsByRoot(modules);
        return new Found(modules, apis, importOwners(loader, idsByRoot), rootOwners(idsByRoot));
    }

    static Found recorded(RecordedDescriptors recorded, ClassLoader loader) {
        List<ModuleDescriptor> modules = Descriptors.parseModules(streams(recorded.modules()));
        Map<String, List<String>> idsByRoot = new TreeMap<>();
        for (ModuleDescriptor module : modules) {
            try {
                Set<String> roots = new TreeSet<>();
                for (URL resource : Collections.list(loader.getResources(MODULES + module.id() + ".properties"))) {
                    roots.add(root(resource.toString(), MODULES));
                }
                roots.forEach(root -> idsByRoot.computeIfAbsent(root, key -> new ArrayList<>()).add(module.id()));
            } catch (IOException e) {
                throw new TopolithException(unreadable(MODULES + module.id() + ".properties", e));
            }
        }
        return new Found(modules, Descriptors.parseApis(streams(recorded.apis())), recorded.importOwners(),
                rootOwners(idsByRoot));
    }

    /** Known-name lookups for JVM AOT drift checks; topology resolution still uses generated content. */
    static Found runtime(ClassLoader loader, Set<String> ids) {
        List<Diagnostic> problems = new ArrayList<>();
        Map<String, InputStream> modules = read(loader, MODULES, ids, problems);
        Map<String, InputStream> apis = read(loader, APIS, ids, problems);
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
        var descriptors = Descriptors.parseModules(modules);
        var apiDescriptors = Descriptors.parseApis(apis);
        Identity.validateModules(descriptors);
        return new Found(descriptors, apiDescriptors, Map.of(), Map.of());
    }

    private static Map<String, InputStream> read(ClassLoader loader, String directory, Set<String> ids,
            List<Diagnostic> problems) {
        Map<String, InputStream> files = new TreeMap<>();
        for (String id : ids) {
            String name = directory + id + ".properties";
            try {
                for (URL resource : Collections.list(loader.getResources(name))) {
                    try (InputStream input = resource.openStream()) {
                        files.putIfAbsent(resource.toString(), new ByteArrayInputStream(input.readAllBytes()));
                    } catch (IOException e) {
                        problems.add(unreadable(resource.toString(), e));
                    }
                }
            } catch (IOException e) {
                problems.add(unreadable(name, e));
            }
        }
        return files;
    }

    private static Map<String, InputStream> streams(Map<String, String> content) {
        Map<String, InputStream> streams = new TreeMap<>();
        content.forEach((source, value) -> streams.put(source,
                new ByteArrayInputStream(value.getBytes(StandardCharsets.ISO_8859_1))));
        return streams;
    }

    private static Map<String, String> rootOwners(Map<String, List<String>> idsByRoot) {
        Map<String, String> owners = new TreeMap<>();
        idsByRoot.forEach((root, ids) -> {
            if (ids.size() == 1) {
                owners.put(root, ids.get(0));
            }
        });
        return owners;
    }

    static void checkApplicationConfiguration(PathMatchingResourcePatternResolver resolver,
            Collection<ModuleDescriptor> modules, Set<String> hostRoots) {
        for (var entry : idsByRoot(modules).entrySet()) {
            String root = entry.getKey();
            if (hostRoots.contains(root)) {
                continue;
            }
            try {
                // Start at the descriptor root even when the JAR has no config/ directory entry.
                for (String pattern : List.of("application.*", "application-*.*", "?onfig/application*")) {
                    for (Resource resource : resolver.getResources(root + pattern)) {
                        String url = resource.getURL().toExternalForm();
                        if ((url.startsWith(root + "application") || url.startsWith(root + "config/application"))
                                && resource.isReadable()) {
                            String id = Collections.min(entry.getValue());
                            throw new TopolithException(new Diagnostic(TopolithCode.TL0094,
                                    "Module '" + id + "' ships Boot application configuration at " + url + ".",
                                    "Move the module defaults to 'config/modules/" + id + ".yml'."));
                        }
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Cannot check for Boot application configuration in " + root, e);
            }
        }
    }

    private static Map<String, List<String>> idsByRoot(Collection<ModuleDescriptor> modules) {
        Map<String, List<String>> idsByRoot = new TreeMap<>();
        for (ModuleDescriptor module : modules) {
            idsByRoot.computeIfAbsent(root(module.source(), MODULES), key -> new ArrayList<>()).add(module.id());
        }
        return idsByRoot;
    }

    /** The files by URL string; a URL reached twice is one file. */
    private static Map<String, InputStream> read(PathMatchingResourcePatternResolver resolver, String directory,
            List<Diagnostic> problems) {
        Map<String, InputStream> files = new TreeMap<>();
        try {
            for (Resource resource : resolver.getResources("classpath*:" + directory + "*.properties")) {
                String source = resource.getURL().toString();
                try {
                    files.putIfAbsent(source, new ByteArrayInputStream(resource.getContentAsByteArray()));
                } catch (IOException e) {
                    problems.add(unreadable(source, e));
                }
            }
        } catch (IOException e) {
            problems.add(unreadable(directory, e));
        }
        return files;
    }

    private static Diagnostic unreadable(String source, IOException e) {
        return new Diagnostic(TopolithCode.TL0013, source + ": the file cannot be read (" + e.getMessage() + ").",
                "Check that the JAR or directory is readable.");
    }

    /**
     * An entry of an imports file is owned by the module whose sole module descriptor sits in the same classpath root
     * as the imports file or as the entry's {@code .class} resource (the class is looked up as a resource, never
     * loaded). Split output directories put the descriptor and the class in one root and the imports file in another.
     * When the two roots name different modules, or a root holds several module descriptors, nobody owns the entry.
     */
    private static Map<String, String> importOwners(ClassLoader loader, Map<String, List<String>> idsByRoot) {
        Map<String, String> owners = new TreeMap<>();
        if (idsByRoot.isEmpty()) {
            return owners;
        }
        try {
            for (URL file : Collections.list(loader.getResources(AUTO_CONFIGURATION_IMPORTS))) {
                String fileOwner = soleId(idsByRoot, root(file.toString(), AUTO_CONFIGURATION_IMPORTS));
                for (String className : classNames(file)) {
                    URL resource = loader.getResource(className.replace('.', '/') + ".class");
                    String classOwner = resource == null ? null
                            : soleId(idsByRoot, root(resource.toString(), className.replace('.', '/') + ".class"));
                    if (fileOwner == null || classOwner == null || fileOwner.equals(classOwner)) {
                        String owner = fileOwner != null ? fileOwner : classOwner;
                        if (owner != null) {
                            owners.putIfAbsent(className, owner);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new TopolithException(unreadable(AUTO_CONFIGURATION_IMPORTS, e));
        }
        return owners;
    }

    private static String soleId(Map<String, List<String>> idsByRoot, String root) {
        List<String> ids = idsByRoot.get(root);
        return ids != null && ids.size() == 1 ? ids.get(0) : null;
    }

    /** The URL string up to the resource path: the root of the JAR or directory that holds the resource. */
    static String root(String url, String path) {
        int at = url.lastIndexOf(path);
        return at < 0 ? url : url.substring(0, at);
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

    private static List<String> classNames(URL file) throws IOException {
        List<String> names = new ArrayList<>();
        try (InputStream in = file.openStream()) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                int comment = line.indexOf('#');
                String name = (comment < 0 ? line : line.substring(0, comment)).trim();
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
        }
        return names;
    }
}
