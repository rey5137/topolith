package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class LiquibaseNativeResourcesTest {
    @TempDir
    Path temp;

    @ParameterizedTest
    @ValueSource(strings = {"internal", "none"})
    void ac_aot_09_native_host_include_all_rejects_module_files_with_tl0020(String mode) throws Exception {
        check("db/modules/sample/changes", mode, true);
    }

    @Test
    void ac_aot_09_native_host_include_all_accepts_host_files() throws Exception {
        check("db/host/changes", "none", false);
    }

    @Test
    void ac_aot_09_module_liquibase_include_all_uses_the_spring_native_resolver() throws Exception {
        Path root = Fixtures.dir(temp, "module");
        Fixtures.resource(root, "db/modules/sample/db.changelog-master.yaml", includeAll("changes", true));
        Fixtures.resource(root, "db/modules/sample/changes/001-marker.yaml", changeSet());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()},
                getClass().getClassLoader())) {
            NativeResources resources = new NativeResources(loader, root);
            EmbeddedDatabase database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                    .setType(EmbeddedDatabaseType.H2).build();
            try {
                new ApplicationContextRunner().withClassLoader(loader)
                        .withBean("dataSource", EmbeddedDatabase.class, () -> database)
                        .run(context -> {
                            var runner = LiquibaseModulesAutoConfiguration.ModuleLiquibase.create("sample", null, null,
                                    context.getBeanFactory(), context.getEnvironment());
                            runner.setResourceLoader(resources);
                            runner.afterPropertiesSet();
                            assertEquals(7, new JdbcTemplate(database).queryForObject(
                                    "select id from native_marker", Integer.class));
                        });
            } finally {
                database.shutdown();
            }
        }
    }

    private void check(String directory, String mode, boolean rejected) throws Exception {
        Path module = Fixtures.dir(temp, "module");
        Path host = Fixtures.dir(temp, "host");
        Fixtures.module(module, "sample", "com.example.sample", List.of());
        Fixtures.resource(module, "db/modules/sample/changes/001-marker.yaml", changeSet());
        Fixtures.resource(host, "db/host/master.yaml", includeAll(directory, false));
        Fixtures.resource(host, "db/host/changes/001-marker.yaml", changeSet());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {module.toUri().toURL(), host.toUri().toURL()},
                getClass().getClassLoader())) {
            NativeResources resources = new NativeResources(loader, module, host);
            new ApplicationContextRunner().withClassLoader(loader)
                    .withPropertyValues("topolith.modules.sample.mode=" + mode)
                    .withInitializer(context -> {
                        TopologyResolver.resolve(context.getBeanFactory(), context.getEnvironment(), loader);
                        var check = new LiquibaseModulesAutoConfiguration.ChangelogCheck(
                                context.getEnvironment(), true);
                        check.setBeanFactory(context.getBeanFactory());
                        check.setBeanClassLoader(resources.getClassLoader());
                        check.setResourceLoader(resources);
                        context.getBeanFactory().addBeanPostProcessor(check);
                    })
                    .withBean("hostLiquibase", SpringLiquibase.class, () -> {
                        SpringLiquibase liquibase = new SpringLiquibase();
                        liquibase.setChangeLog("classpath:db/host/master.yaml");
                        liquibase.setShouldRun(false);
                        return liquibase;
                    }).run(context -> {
                        if (!rejected) {
                            assertNull(context.getStartupFailure());
                            return;
                        }
                        Throwable failure = context.getStartupFailure();
                        assertNotNull(failure, "native includeAll must find the module files");
                        while (failure != null && !(failure instanceof TopolithException)) {
                            failure = failure.getCause();
                        }
                        if (!(failure instanceof TopolithException topolith)) {
                            fail("no TL0020 in " + context.getStartupFailure());
                            return;
                        }
                        assertEquals(List.of(TopolithCode.TL0020), topolith.diagnostics().stream()
                                .map(Diagnostic::code).toList());
                        assertTrue(topolith.getMessage().contains("belongs to module 'sample'"));
                    });
        }
    }

    private static String includeAll(String path, boolean relative) {
        return """
                databaseChangeLog:
                  - includeAll:
                      path: %s
                      relativeToChangelogFile: %s
                      errorIfMissingOrEmpty: false
                """.formatted(path, relative);
    }

    private static String changeSet() {
        return """
                databaseChangeLog:
                  - changeSet:
                      id: marker
                      author: test
                      changes:
                        - sql: create table native_marker (id integer); insert into native_marker values (7);
                """;
    }

    /** Exact resource lookups work, but the class loader cannot enumerate directories in the image. */
    private static final class NativeResources extends PathMatchingResourcePatternResolver {
        private final Map<String, Resource> files = new LinkedHashMap<>();
        private final ClassLoader nativeLoader;

        NativeResources(ClassLoader parent, Path... roots) throws IOException {
            super(parent);
            for (Path root : roots) {
                try (var paths = Files.walk(root)) {
                    for (Path file : paths.filter(Files::isRegularFile).toList()) {
                        String path = root.relativize(file).toString().replace('\\', '/');
                        files.put(path, resource(path, Files.readAllBytes(file)));
                    }
                }
            }
            nativeLoader = new ClassLoader(parent) {
                @Override
                public Enumeration<URL> getResources(String name) throws IOException {
                    Resource resource = files.get(name);
                    return name.startsWith("db/") ? Collections.enumeration(resource == null
                            ? List.of() : List.of(resource.getURL())) : super.getResources(name);
                }
            };
        }

        @Override
        public ClassLoader getClassLoader() {
            return nativeLoader;
        }

        @Override
        public Resource getResource(String location) {
            Resource resource = files.get(path(location));
            return resource == null ? super.getResource(location) : resource;
        }

        @Override
        public Resource[] getResources(String location) {
            AntPathMatcher matcher = new AntPathMatcher();
            String pattern = path(location);
            return files.entrySet().stream().filter(entry -> matcher.match(pattern, entry.getKey()))
                    .map(Map.Entry::getValue).toArray(Resource[]::new);
        }

        private static String path(String location) {
            return location.replaceFirst("^classpath\\*?:", "").replaceFirst("^/", "");
        }

        private Resource resource(String path, byte[] bytes) throws IOException {
            URL url = new URL(null, "resource:/" + path, new URLStreamHandler() {
                @Override
                protected URLConnection openConnection(URL ignored) throws IOException {
                    throw new IOException("native directory scanning unavailable");
                }
            });
            return new ByteArrayResource(bytes) {
                @Override
                public URL getURL() {
                    return url;
                }

                @Override
                public String getFilename() {
                    return path.substring(path.lastIndexOf('/') + 1);
                }

                @Override
                public Resource createRelative(String relativePath) throws IOException {
                    String relative = StringUtils.applyRelativePath(path, relativePath);
                    Resource resource = files.get(relative);
                    return resource == null ? resource(relative, new byte[0]) : resource;
                }
            };
        }
    }
}
