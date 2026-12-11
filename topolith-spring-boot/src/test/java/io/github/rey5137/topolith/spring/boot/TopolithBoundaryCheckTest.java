package io.github.rey5137.topolith.spring.boot;

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.fixture.host.Hosts.Host;
import io.github.rey5137.topolith.spring.boot.internal.BaselineResources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

class TopolithBoundaryCheckTest {
    @TempDir
    Path root;

    private Path fixture(String reference, String baseline, boolean jar) throws Exception {
        Path classes = Files.createDirectories(root.resolve("classes"));
        Path alpha = root.resolve("src/fixture/alpha/Caller.java");
        Path hidden = root.resolve("src/fixture/beta/Hidden.java");
        Path api = root.resolve("src/fixture/beta/api/Contract.java");
        Files.createDirectories(alpha.getParent());
        Files.createDirectories(hidden.getParent());
        Files.createDirectories(api.getParent());
        Files.writeString(alpha, "package fixture.alpha; public class Caller { public " + reference + " field; }");
        Files.writeString(hidden, "package fixture.beta; public class Hidden {} ");
        Files.writeString(api, "package fixture.beta.api; public class Contract {} ");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(),
                alpha.toString(), hidden.toString(), api.toString()));
        Fixtures.module(classes, "alpha", "fixture.alpha", List.of("fixture.alpha.api"));
        Fixtures.module(classes, "beta", "fixture.beta", List.of("fixture.beta.api"));
        if (baseline != null) {
            Fixtures.resource(classes, "META-INF/topolith/baseline/alpha.txt", baseline);
        }
        if (!jar) {
            return classes;
        }
        Path archive = root.resolve("fixture.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(archive)); var paths = Files.walk(classes)) {
            for (Path path : paths.filter(p -> !p.equals(classes)).sorted().toList()) {
                String name = classes.relativize(path).toString().replace('\\', '/');
                out.putNextEntry(new JarEntry(name + (Files.isDirectory(path) ? "/" : "")));
                if (!Files.isDirectory(path)) {
                    Files.copy(path, out);
                }
                out.closeEntry();
            }
        }
        return archive;
    }

    private void run(Path fixture, TopolithCode expected, String... messages) throws Exception {
        run(new Path[] {fixture}, expected, messages);
    }

    private void run(Path[] fixtures, TopolithCode expected, String... messages) throws Exception {
        var urls = new java.net.URL[fixtures.length];
        for (int i = 0; i < fixtures.length; i++) {
            urls[i] = fixtures[i].toUri().toURL();
        }
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader())) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                    .withPropertyValues("topolith.modules.alpha.mode=internal", "topolith.modules.beta.mode=none",
                            "spring.liquibase.enabled=false")
                    .run(context -> {
                        Throwable error = context.getStartupFailure();
                        if (expected == null) {
                            assertNull(error);
                            return;
                        }
                        while (error != null && !(error instanceof TopolithException)) {
                            error = error.getCause();
                        }
                        assertNotNull(error);
                        TopolithException failure = (TopolithException) error;
                        assertEquals(expected, failure.code());
                        for (String message : messages) {
                            assertTrue(failure.getMessage().contains(message), failure.getMessage());
                        }
                    });
        }
    }

    @Test
    void ac_arch_11_non_internal_module_is_not_scanned() throws Exception {
        Path fixture = fixture("fixture.beta.Hidden", null, false);
        try (var loader = new URLClassLoader(new java.net.URL[] {fixture.toUri().toURL()},
                getClass().getClassLoader())) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                    .withPropertyValues("topolith.modules.alpha.mode=none", "topolith.modules.beta.mode=none",
                            "spring.liquibase.enabled=false")
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @Test
    void ac_arch_11_non_api_reference_fails() throws Exception {
        run(fixture("fixture.beta.Hidden", null, false), TopolithCode.TL0012,
                "fixture.alpha.Caller", "fixture.beta.Hidden");
    }

    @Test
    void ac_arch_11_generic_signature_reference_fails() throws Exception {
        run(fixture("java.util.List<fixture.beta.Hidden>", null, false), TopolithCode.TL0012,
                "fixture.alpha.Caller", "fixture.beta.Hidden");
    }

    @Test
    void ac_arch_11_different_frozen_pair_does_not_suppress() throws Exception {
        run(fixture("fixture.beta.Hidden", "fixture.alpha.Other -> fixture.beta.Hidden\n", false),
                TopolithCode.TL0012, "fixture.alpha.Caller", "fixture.beta.Hidden");
    }

    @Test
    void ac_arch_17_annotation_only_reference_fails() throws Exception {
        Path classes = fixture("java.lang.Object", null, false);
        Path annotation = root.resolve("src/fixture/beta/Marker.java");
        Path caller = root.resolve("src/fixture/alpha/Caller.java");
        Files.writeString(annotation, "package fixture.beta; public @interface Marker {} ");
        Files.writeString(caller, "package fixture.alpha; @fixture.beta.Marker public class Caller {} ");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(),
                caller.toString(), annotation.toString()));
        run(classes, TopolithCode.TL0012, "fixture.alpha.Caller", "fixture.beta.Marker");
    }

    @Test
    void ac_arch_33_annotation_class_value_reference_fails() throws Exception {
        Path classes = fixture("java.lang.Object", null, false);
        Path annotation = root.resolve("src/fixture/alpha/Marker.java");
        Path caller = root.resolve("src/fixture/alpha/Caller.java");
        Files.writeString(annotation, "package fixture.alpha; public @interface Marker { Class<?> value(); } ");
        Files.writeString(caller, "package fixture.alpha; @Marker(fixture.beta.Hidden.class) public class Caller {} ");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-cp", classes.toString(),
                "-d", classes.toString(), caller.toString(), annotation.toString()));
        run(classes, TopolithCode.TL0012, "fixture.alpha.Caller", "fixture.beta.Hidden");
    }

    @Test
    void ac_arch_12_packaged_baseline_freezes_pair() throws Exception {
        run(fixture("fixture.beta.Hidden", "fixture.alpha.Caller -> fixture.beta.Hidden\n", true), null);
    }

    @Test
    void ac_arch_13_api_reference_passes() throws Exception {
        run(fixture("fixture.beta.api.Contract", null, false), null);
    }

    @Test
    void ac_arch_15_baseline_ignores_comments_and_blank_lines() throws Exception {
        run(fixture("fixture.beta.Hidden", "# frozen\n\nfixture.alpha.Caller -> fixture.beta.Hidden\n", false), null);
    }

    @Test
    void ac_arch_16_malformed_baseline_names_resource_and_line() throws Exception {
        run(fixture("fixture.beta.Hidden", "not a pair\n", true), TopolithCode.TL0030, "alpha.txt", "not a pair");
    }

    @Test
    void ac_arch_53_malformed_table_line_fails_startup() throws Exception {
        String malformed = "table alpha -> main:public...orders";
        run(fixture("fixture.beta.Hidden", malformed + "\n", true), TopolithCode.TL0030, "alpha.txt", malformed);
    }

    @Test
    void ac_arch_53_beanless_table_line_invalidates_the_packaged_baseline() throws Exception {
        String beanless = "table alpha -> public.orders";
        run(fixture("fixture.beta.Hidden", PAIR + beanless + "\ntable-frozen\n", true),
                TopolithCode.TL0030, "alpha.txt", beanless);
    }

    /** A second class-path root without a descriptor, holding {@code fixture.alpha.CallerTest}. */
    private Path extraRoot(Path classes, String baseline) throws Exception {
        Path extra = Files.createDirectories(root.resolve("extra"));
        Path source = root.resolve("src-extra/fixture/alpha/CallerTest.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package fixture.alpha; public class CallerTest { public fixture.beta.Hidden f; }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-cp", classes.toString(), "-d",
                extra.toString(), source.toString()));
        if (baseline != null) {
            Fixtures.resource(extra, "META-INF/topolith/baseline/alpha.txt", baseline);
        }
        return extra;
    }

    @Test
    void ac_arch_11_a_violating_class_in_a_root_without_the_descriptor_is_not_scanned() throws Exception {
        Path classes = fixture("fixture.beta.api.Contract", null, false);
        run(new Path[] {classes, extraRoot(classes, null)}, null);
    }

    @Test
    void ac_arch_11_the_same_class_in_the_descriptor_root_fails() throws Exception {
        Path classes = fixture("fixture.beta.api.Contract", null, false);
        Path extra = extraRoot(classes, null);
        Files.createDirectories(classes.resolve("fixture/alpha"));
        Files.move(extra.resolve("fixture/alpha/CallerTest.class"), classes.resolve("fixture/alpha/CallerTest.class"));
        run(new Path[] {classes, extra}, TopolithCode.TL0012, "fixture.alpha.CallerTest", "fixture.beta.Hidden");
    }

    private static final String PAIR = "fixture.alpha.Caller -> fixture.beta.Hidden\n";

    @ParameterizedTest
    @ValueSource(strings = {"resources", "classes/resources"})
    void ac_arch_15_a_baseline_in_a_directory_root_without_a_descriptor_waives_the_pair(String resourceRoot)
            throws Exception {
        Path classes = fixture("fixture.beta.Hidden", null, false);
        Path resources = Files.createDirectories(root.resolve(resourceRoot));
        Fixtures.resource(resources, "META-INF/topolith/baseline/alpha.txt", PAIR);
        run(new Path[] {classes, resources}, null);
    }

    @Test
    void ac_arch_15_a_baseline_in_a_jar_without_a_descriptor_fails_tl0030() throws Exception {
        Path classes = fixture("fixture.beta.Hidden", null, false);
        Path archive = root.resolve("resources.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(archive))) {
            out.putNextEntry(new JarEntry("META-INF/topolith/baseline/alpha.txt"));
            out.write(PAIR.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        run(new Path[] {classes, archive}, TopolithCode.TL0030, "alpha.txt", "resources.jar");
    }

    @Test
    void ac_arch_15_baselines_in_the_descriptor_root_and_a_resource_directory_fail_tl0030_naming_both()
            throws Exception {
        Path classes = fixture("fixture.beta.Hidden", PAIR, false);
        Path resources = Files.createDirectories(root.resolve("resources"));
        Fixtures.resource(resources, "META-INF/topolith/baseline/alpha.txt", PAIR);
        run(new Path[] {classes, resources}, TopolithCode.TL0030, "exists twice", classes.toUri().toURL().toString(),
                resources.toUri().toURL().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"classes/foreign", "classes-foreign"})
    void ac_arch_15_a_baseline_in_another_modules_descriptor_root_fails_tl0030(String foreignRoot) throws Exception {
        Path classes = fixture("fixture.beta.Hidden", null, false);
        Path other = Files.createDirectories(root.resolve(foreignRoot));
        Files.delete(classes.resolve("META-INF/topolith/modules/beta.properties"));
        Fixtures.module(other, "beta", "fixture.beta", List.of("fixture.beta.api"));
        Fixtures.resource(other, BoundaryBaseline.resource("alpha"), PAIR + "table alpha -> main:public.orders\n");
        run(new Path[] {classes, other}, TopolithCode.TL0030, other.toUri().toURL().toString(), "descriptor root");
    }

    @Test
    void ac_arch_16_the_fix_it_names_the_baseline_tooling() throws Exception {
        try (var loader = new URLClassLoader(new java.net.URL[] {fixture("fixture.beta.Hidden", "bad\n", false)
                .toUri().toURL()}, getClass().getClassLoader())) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                    .withPropertyValues("topolith.modules.alpha.mode=internal", "topolith.modules.beta.mode=none",
                            "spring.liquibase.enabled=false")
                    .run(context -> {
                        Throwable error = context.getStartupFailure();
                        while (!(error instanceof TopolithException)) {
                            error = error.getCause();
                        }
                        assertTrue(error.toString().contains("TopolithBaseline"), error.toString());
                    });
        }
    }

    @Test
    void ac_arch_11_root_prefix_matches_nested_jar_urls() {
        String descriptor = "jar:nested:/app.jar/!BOOT-INF/classes/!/META-INF/topolith/modules/a.properties";
        String root = DescriptorDiscovery.root(descriptor, DescriptorDiscovery.MODULES);
        assertEquals("jar:nested:/app.jar/!BOOT-INF/classes/!/", root);
        var roots = java.util.Set.of(root);
        assertTrue(TopolithBoundaryCheck.inRoot("jar:nested:/app.jar/!BOOT-INF/classes/!/fixture/a/X.class", roots));
        assertFalse(TopolithBoundaryCheck.inRoot("jar:nested:/app.jar/!BOOT-INF/lib/other.jar!/fixture/a/Y.class",
                roots));
    }

    @Test
    void ac_arch_11_descriptor_roots_of_an_unknown_module_are_empty() throws Exception {
        try (var loader = new URLClassLoader(new java.net.URL[0], getClass().getClassLoader())) {
            assertTrue(BaselineResources.descriptorRoots(loader, "missing").isEmpty());
        }
    }
    @ParameterizedTest
    @CsvSource({
            "jar:nested:/app.jar/!BOOT-INF/lib/a.jar!/, jar:nested:/app.jar/!BOOT-INF/lib/b.jar!/",
            "jar:file:/app.jar!/, jar:file:/app.jar!/BOOT-INF/lib/b.jar!/"
    })
    void ac_arch_36_jar_baselines_are_accepted_only_from_their_descriptor_root(String ownerRoot, String foreignRoot)
            throws Exception {
        String resource = BoundaryBaseline.resource("alpha");
        URL descriptor = jarResource(ownerRoot + "META-INF/topolith/modules/alpha.properties");
        URL ownerBaseline = jarResource(ownerRoot + resource);
        URL foreignBaseline = jarResource(foreignRoot + resource);
        var owner = jarResources(descriptor, ownerBaseline);
        var foreign = jarResources(descriptor, foreignBaseline);
        var roots = BaselineResources.descriptorRoots(owner, "alpha");
        assertEquals(java.util.Set.of(ownerRoot), roots);
        assertSame(ownerBaseline, BaselineResources.find(owner, "alpha", roots));
        var failure = assertThrows(TopolithException.class, () -> BaselineResources.find(foreign, "alpha", roots));
        assertEquals(TopolithCode.TL0030, failure.code());
        assertTrue(failure.getMessage().contains(foreignBaseline.toExternalForm()), failure.getMessage());
    }

    private static ClassLoader jarResources(URL descriptor, URL baseline) {
        return new ClassLoader() {
            @Override
            public Enumeration<URL> getResources(String name) {
                return switch (name) {
                    case "META-INF/topolith/modules/alpha.properties" -> Collections.enumeration(List.of(descriptor));
                    case "META-INF/topolith/baseline/alpha.txt" -> Collections.enumeration(List.of(baseline));
                    default -> Collections.emptyEnumeration();
                };
            }
        };
    }

    private static URL jarResource(String source) throws Exception {
        return URL.of(URI.create(source), new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                throw new AssertionError("Ownership must be checked before reading " + url);
            }
        });
    }

    @Test
    void ac_arch_37_split_gradle_roots_read_descriptors_baselines_and_migrations() throws Exception {
        Path classes = fixture("fixture.beta.Hidden", null, false);
        Path gradleClasses = root.resolve("build/classes/java/main");
        Path resources = root.resolve("build/resources/main");
        Files.createDirectories(gradleClasses.getParent());
        Files.move(classes, gradleClasses);
        Files.createDirectories(resources.resolve("META-INF/topolith"));
        Fixtures.resource(resources, "db/modules/alpha/V1__fixture.sql", "select 1;");
        try (var loader = new URLClassLoader(new java.net.URL[] {gradleClasses.toUri().toURL(),
                resources.toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals(List.of("alpha", "beta"), DescriptorDiscovery.discover(loader).modules().stream()
                    .map(module -> module.id()).sorted().toList());
            assertNotNull(loader.loadClass("fixture.alpha.Caller"));
            assertTrue(ModuleMigrations.hasFlywayScripts(loader, "alpha"));
        }
        run(new Path[] {gradleClasses, resources}, TopolithCode.TL0012, "fixture.alpha.Caller", "fixture.beta.Hidden");
        Fixtures.resource(resources, "META-INF/topolith/baseline/alpha.txt", PAIR);
        run(new Path[] {gradleClasses, resources}, null);
        Files.delete(resources.resolve("META-INF/topolith/baseline/alpha.txt"));
        run(new Path[] {gradleClasses, resources}, TopolithCode.TL0012, "fixture.alpha.Caller", "fixture.beta.Hidden");
    }

    @Test
    void ac_mode_65_restart_style_child_loader_resolves_topology_on_each_context() throws Exception {
        Path classes = fixture("fixture.beta.api.Contract", null, false);
        for (int restart = 0; restart < 2; restart++) {
            try (var loader = new URLClassLoader(new java.net.URL[] {classes.toUri().toURL()},
                    getClass().getClassLoader())) {
                String active = restart == 0 ? "alpha" : "beta";
                String inactive = restart == 0 ? "beta" : "alpha";
                assertSame(loader, loader.loadClass("fixture.alpha.Caller").getClassLoader());
                assertEquals(2, DescriptorDiscovery.discover(loader).modules().size());
                new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                        .withPropertyValues("topolith.modules." + active + ".mode=internal",
                                "topolith.modules." + inactive + ".mode=none", "spring.liquibase.enabled=false")
                        .run(context -> {
                            assertNull(context.getStartupFailure());
                            assertEquals(java.util.Set.of(active),
                                    context.getBean(io.github.rey5137.topolith.core.Topology.class).internal());
                        });
            }
        }
    }

}
