package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.CRC32;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.loader.net.protocol.Handlers;
import org.springframework.boot.loader.net.protocol.jar.JarUrl;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TopologyGeneratedOwnershipTest {
    private static final String RESOURCE = TopologyEnvironmentPostProcessor.RESOURCE;
    private static final String SOURCE = TopologyEnvironmentPostProcessor.SOURCE_NAME;
    private static final String MODE = "topolith.modules.sample.mode";
    private static final String HOST_CLASS = Owner.class.getName().replace('.', '/') + ".class";

    @TempDir
    Path temp;

    @ParameterizedTest
    @CsvSource({"jar, true", "jar, false", "exploded, true", "exploded, false"})
    void ac_topo_16_host_and_dependency_copies_fail_in_both_classpath_orders(String layout, boolean hostFirst)
            throws Exception {
        Path host;
        if (layout.equals("jar")) {
            host = jar("host", true, "none");
        } else {
            host = exploded("host", "none");
            writeMainClass(host);
        }
        Path dependency = jar("dependency", false, "internal");
        try (var loader = hostFirst ? loader(host, dependency) : loader(dependency, host)) {
            var environment = new StandardEnvironment();
            assertRejected(environment, loader, loader.loadClass(Owner.class.getName()), host, dependency);
            assertThat(environment.getPropertySources().contains(SOURCE)).isFalse();
        }
    }

    @Test
    void ac_topo_16_dependency_only_jar_cannot_supply_the_host_topology() throws Exception {
        Path host = jar("host", true, null);
        Path dependency = jar("dependency", false, "internal");
        try (var loader = loader(dependency, host)) {
            assertRejected(new StandardEnvironment(), loader, loader.loadClass(Owner.class.getName()), dependency);
        }
    }

    @Test
    void ac_topo_12_sole_host_jar_supplies_topology() throws Exception {
        Path host = jar("host", true, "none");
        try (var loader = loader(host)) {
            var environment = new StandardEnvironment();
            process(environment, loader, loader.loadClass(Owner.class.getName()));
            assertThat(environment.getProperty(MODE)).isEqualTo("none");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BOOT-INF", "WEB-INF"})
    void ac_topo_12_executable_archive_root_supplies_topology(String layout) throws Exception {
        Path host = executableArchive(layout, true);
        Handlers.register();
        URL classes = JarUrl.create(host.toFile(), layout + "/classes/");
        URL root = JarUrl.create(host.toFile());
        try (var loader = new URLClassLoader(new URL[] {classes, root}, ClassLoader.getPlatformClassLoader())) {
            var environment = new StandardEnvironment();
            process(environment, loader, loader.loadClass(Owner.class.getName()));
            assertThat(environment.getProperty(MODE)).isEqualTo("none");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ac_topo_16_standard_war_url_checks_which_archive_owns_the_outer_root(boolean sameArchive) throws Exception {
        Path withTopology = executableArchive("WEB-INF", true);
        Path host = withTopology;
        if (!sameArchive) {
            withTopology = Files.move(withTopology, temp.resolve("other app.war"));
            host = executableArchive("WEB-INF", false);
        }
        URL classes = URI.create("jar:" + host.toUri() + "!/WEB-INF/classes/").toURL();
        try (var loader = new URLClassLoader(new URL[] {classes, withTopology.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            var environment = new StandardEnvironment();
            Class<?> main = loader.loadClass(Owner.class.getName());
            assertThat(main.getProtectionDomain().getCodeSource().getLocation()).hasToString(classes.toString());
            if (sameArchive) {
                process(environment, loader, main);
                assertThat(environment.getProperty(MODE)).isEqualTo("none");
            } else {
                var failure = assertThrows(TopolithException.class, () -> process(environment, loader, main));
                assertThat(failure.code()).isEqualTo(TopolithCode.TL0091);
                assertThat(failure).hasMessageContaining("other%20app.war!/" + RESOURCE);
            }
        }
    }

    @Test
    void ac_topo_16_sole_embedded_copy_is_host_owned_only_in_a_native_image() throws Exception {
        URL embedded = embeddedResource("host");
        var application = embeddedApplication(embedded);
        assertThat(TopologyEnvironmentPostProcessor.ownedResource(application, true)).isSameAs(embedded);
        var failure = assertThrows(TopolithException.class,
                () -> TopologyEnvironmentPostProcessor.ownedResource(application, false));
        assertThat(failure.code()).isEqualTo(TopolithCode.TL0091);
    }

    @Test
    void ac_topo_16_multiple_embedded_copies_fail_in_a_native_image() throws Exception {
        URL host = embeddedResource("host");
        URL dependency = embeddedResource("dependency");
        var application = embeddedApplication(host, dependency);
        var failure = assertThrows(TopolithException.class,
                () -> TopologyEnvironmentPostProcessor.ownedResource(application, true));
        assertThat(failure.code()).isEqualTo(TopolithCode.TL0091);
        assertThat(failure).hasMessageContaining(host.toString()).hasMessageContaining(dependency.toString());
    }

    @ParameterizedTest
    @CsvSource({"BOOT-INF, true", "BOOT-INF, false", "WEB-INF, true", "WEB-INF, false"})
    void ac_topo_16_executable_archive_dependency_copy_is_foreign(String layout, boolean hostCopy) throws Exception {
        Path host = executableArchive(layout, hostCopy);
        Handlers.register();
        URL classes = JarUrl.create(host.toFile(), layout + "/classes/");
        URL root = JarUrl.create(host.toFile());
        URL library = JarUrl.create(host.toFile(), layout + "/lib/dependency.jar");
        try (var loader = new URLClassLoader(new URL[] {classes, root, library},
                ClassLoader.getPlatformClassLoader())) {
            var environment = new StandardEnvironment();
            Class<?> main = loader.loadClass(Owner.class.getName());
            var failure = assertThrows(TopolithException.class, () -> process(environment, loader, main));
            assertThat(failure.code()).isEqualTo(TopolithCode.TL0091);
            assertThat(failure.getMessage()).contains(library + RESOURCE);
            if (hostCopy) {
                assertThat(failure.getMessage()).contains(root + RESOURCE);
            }
            assertThat(environment.getPropertySources().contains(SOURCE)).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"target/test-classes:target/classes", "out/classes:out/resources"})
    void ac_topo_12_exploded_copy_can_live_in_a_different_root_from_main(String layout) throws Exception {
        String[] paths = layout.split(":");
        Path classes = temp.resolve(paths[0]);
        Path resources = exploded(paths[1], "none");
        writeMainClass(classes);
        try (var loader = loader(classes, resources)) {
            var environment = new StandardEnvironment();
            process(environment, loader, loader.loadClass(Owner.class.getName()));
            assertThat(environment.getProperty(MODE)).isEqualTo("none");
        }
    }

    @Test
    void ac_topo_16_no_main_accepts_one_jar_copy_and_rejects_two_copies() throws Exception {
        Path jar = jar("host", false, "none");
        Path resources = exploded("classes", "internal");
        try (var sole = loader(jar); var both = loader(jar, resources); var exploded = loader(resources)) {
            var environment = new StandardEnvironment();
            process(environment, sole, null);
            assertThat(environment.getProperty(MODE)).isEqualTo("none");
            assertRejected(environment, both, null, jar, resources);
            process(environment, exploded, null);
            assertThat(environment.getProperty(MODE)).isEqualTo("internal");
        }
    }

    @Test
    void ac_topo_16_two_exploded_roots_fail_even_with_a_main_class() throws Exception {
        Path host = exploded("classes", "none");
        Path sibling = exploded("sibling", "internal");
        try (var loader = loader(host, sibling)) {
            assertRejected(new StandardEnvironment(), loader, Owner.class, host, sibling);
        }
    }

    @Test
    void ac_topo_12_child_sharing_environment_reuses_only_the_same_owned_origin() throws Exception {
        Path parent = jar("parent", true, "none");
        Path child = exploded("child", "internal");
        try (var parentLoader = loader(parent); var childLoader = loader(child); var empty = loader()) {
            Class<?> parentMain = parentLoader.loadClass(Owner.class.getName());
            var environment = new StandardEnvironment();
            process(environment, parentLoader, parentMain);
            var original = environment.getPropertySources().get(SOURCE);
            process(environment, parentLoader, parentMain);
            assertThat(environment.getPropertySources().get(SOURCE)).isSameAs(original);
            assertRejected(environment, parentLoader, Owner.class, parent);

            process(environment, childLoader, Owner.class);
            assertThat(environment.getPropertySources().get(SOURCE)).isNotSameAs(original);
            assertThat(environment.getProperty(MODE)).isEqualTo("internal");
            process(environment, empty, Owner.class);
            assertThat(environment.getPropertySources().contains(SOURCE)).isFalse();
        }
    }

    private static void assertRejected(StandardEnvironment environment, ClassLoader loader, Class<?> main,
                                       Path... copies) {
        var failure = assertThrows(TopolithException.class, () -> process(environment, loader, main));
        assertThat(failure.code()).isEqualTo(TopolithCode.TL0091);
        for (Path copy : copies) {
            assertThat(failure.getMessage()).contains(copy.getFileName().toString());
        }
    }

    private static void process(StandardEnvironment environment, ClassLoader loader, Class<?> main) {
        var application = new SpringApplication(new DefaultResourceLoader(loader), Owner.class);
        application.setMainApplicationClass(main);
        new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application);
    }

    private static SpringApplication embeddedApplication(URL... urls) {
        ClassLoader loader = new ClassLoader() {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(RESOURCE) ? Collections.enumeration(List.of(urls)) : super.getResources(name);
            }
        };
        var application = new SpringApplication(new DefaultResourceLoader(loader), Owner.class);
        application.setMainApplicationClass(Owner.class);
        return application;
    }

    private static URL embeddedResource(String root) throws IOException {
        return URL.of(URI.create("resource:/" + root + "/" + RESOURCE), new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) throws IOException {
                throw new IOException("Ownership checks only enumerate resources");
            }
        });
    }

    private Path exploded(String path, String mode) throws IOException {
        Path root = temp.resolve(path);
        Fixtures.resource(root, RESOURCE, MODE + "=" + mode + "\n");
        return root;
    }

    private static void writeMainClass(Path classes) throws IOException {
        Path main = classes.resolve(HOST_CLASS);
        Files.createDirectories(main.getParent());
        Files.write(main, ownerClass());
    }

    private Path jar(String name, boolean host, String mode) throws IOException {
        Path file = temp.resolve(name + ".jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
            if (host) {
                jar.putNextEntry(new JarEntry(HOST_CLASS));
                jar.write(ownerClass());
                jar.closeEntry();
            }
            if (mode != null) {
                jar.putNextEntry(new JarEntry(RESOURCE));
                jar.write((MODE + "=" + mode + "\n").getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        return file;
    }

    private Path executableArchive(String layout, boolean hostCopy) throws IOException {
        Path archive = temp.resolve(layout.equals("BOOT-INF") ? "app host.jar" : "app host.war");
        byte[] dependency = Files.readAllBytes(jar("dependency", false, "internal"));
        var crc = new CRC32();
        crc.update(dependency);
        var library = new JarEntry(layout + "/lib/dependency.jar");
        library.setMethod(JarEntry.STORED);
        library.setSize(dependency.length);
        library.setCrc(crc.getValue());
        try (var out = new JarOutputStream(Files.newOutputStream(archive))) {
            out.putNextEntry(new JarEntry(layout + "/classes/"));
            out.closeEntry();
            out.putNextEntry(new JarEntry(layout + "/classes/" + HOST_CLASS));
            out.write(ownerClass());
            out.closeEntry();
            if (hostCopy) {
                out.putNextEntry(new JarEntry(RESOURCE));
                out.write((MODE + "=none\n").getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            out.putNextEntry(library);
            out.write(dependency);
            out.closeEntry();
        }
        return archive;
    }

    private static byte[] ownerClass() throws IOException {
        try (var input = Owner.class.getClassLoader().getResourceAsStream(HOST_CLASS)) {
            return input.readAllBytes();
        }
    }

    private static URLClassLoader loader(Path... classpath) throws IOException {
        URL[] urls = new URL[classpath.length];
        for (int i = 0; i < classpath.length; i++) {
            urls[i] = classpath[i].toUri().toURL();
        }
        return new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
    }

    static class Owner { }
}
