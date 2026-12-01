package io.github.rey5137.topolith.spring.boot;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.ResourceProvider;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.resource.LoadableResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FlywayNativeResourcesTest {
    @TempDir
    Path temp;

    @Test
    void ac_aot_09_provider_lists_and_loads_native_resources_with_configured_names_and_encoding() throws Exception {
        Resource versioned = resource("nested/X1__marker.ddl", "select 'café';");
        Resource repeatable = resource("Y__repeat.sql", "select 2;");
        var resolver = new PathMatchingResourcePatternResolver() {
            @Override
            public Resource[] getResources(String pattern) {
                assertEquals("classpath*:db/modules/sample/**", pattern);
                return new Resource[] {versioned, repeatable, resource("V2__ignored.sql", "select 3;")};
            }
        };
        var configuration = new FluentConfiguration().locations("classpath:db/modules/sample")
                .encoding(StandardCharsets.ISO_8859_1).sqlMigrationPrefix("X").repeatableSqlMigrationPrefix("Y")
                .sqlMigrationSuffixes(".ddl", ".sql");
        var provider = new ModuleFlywayResourceProvider(configuration, resolver);
        var scripts = provider.getResources(configuration.getSqlMigrationPrefix(),
                configuration.getSqlMigrationSuffixes());
        assertEquals(List.of("X1__marker.ddl"), scripts.stream().map(LoadableResource::getFilename).toList());
        LoadableResource script = scripts.iterator().next();
        assertEquals("nested/X1__marker.ddl", script.getRelativePath());
        assertEquals("db/modules/sample/nested/X1__marker.ddl", script.getAbsolutePath());
        assertEquals("/db/modules/sample/nested/X1__marker.ddl", script.getAbsolutePathOnDisk());
        try (BufferedReader reader = new BufferedReader(script.read())) {
            assertEquals("select 'café';", reader.readLine());
        }
        assertSame(script, provider.getResource("NESTED/X1__MARKER.DDL"));
        assertNull(provider.getResource("missing.sql"));
        assertEquals(List.of("Y__repeat.sql"), provider.getResources(configuration.getRepeatableSqlMigrationPrefix(),
                configuration.getSqlMigrationSuffixes()).stream().map(LoadableResource::getFilename).toList());
        assertEquals(List.of(), provider.getResources("X", new String[] {".sql"}));
    }

    private static Resource resource(String path, String sql) {
        return new ByteArrayResource(sql.getBytes(StandardCharsets.ISO_8859_1)) {
            @Override
            public URL getURL() throws IOException {
                return new URL(null, "resource:/db/modules/sample/" + path, new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL url) throws IOException {
                        throw new IOException("directory scanning is unavailable");
                    }
                });
            }

            @Override
            public String getFilename() {
                return path.substring(path.lastIndexOf('/') + 1);
            }
        };
    }

    @ParameterizedTest
    @ValueSource(strings = {"host", "disabled", "own"})
    void ac_aot_09_native_module_flyway_uses_its_own_resource_provider(String source) throws Exception {
        module(source, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"host", "disabled", "own"})
    void ac_aot_09_jvm_module_flyway_keeps_default_scanning(String source) throws Exception {
        module(source, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_aot_09_module_rejects_malformed_utf_8_scripts(boolean nativeImage) throws Exception {
        Path script = temp.resolve("db/modules/sample/V1__marker.sql");
        Files.createDirectories(script.getParent());
        Files.write(script, "create table sample_marker as select 'café' as name;"
                .getBytes(StandardCharsets.ISO_8859_1));
        withModule(nativeImage, flyway -> assertThrows(FlywayException.class, flyway::migrate));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_aot_09_module_accepts_uppercase_sql_suffix(boolean nativeImage) throws Exception {
        Fixtures.resource(temp, "db/modules/sample/V1__init.sql", "create table sample_marker (id integer);");
        Fixtures.resource(temp, "db/modules/sample/V2__seed.SQL", "insert into sample_marker values (7);");
        withModule(nativeImage, flyway -> {
            flyway.migrate();
            assertEquals(7, new JdbcTemplate(flyway.getConfiguration().getDataSource())
                    .queryForObject("select id from sample_marker", Integer.class));
            assertEquals(2, flyway.info().applied().length);
            return null;
        });
    }

    @Test
    void ac_aot_09_native_module_history_and_checksums_match_jvm_for_escaped_paths() throws Exception {
        String path = "release 1+é%/V1__marker.sql";
        Fixtures.resource(temp, "db/modules/sample/" + path,
                "create table sample_marker (id integer); insert into sample_marker values (7);");
        Function<Flyway, List<Migration>> migrate = flyway -> {
            flyway.migrate();
            return Arrays.stream(flyway.info().applied())
                    .map(info -> new Migration(info.getScript(), info.getChecksum())).toList();
        };
        List<Migration> jvm = withModule(false, migrate);
        assertEquals(List.of(path), jvm.stream().map(Migration::script).toList());
        assertEquals(jvm, withModule(true, migrate));
    }

    private record Migration(String script, Integer checksum) {
    }

    private <T> T withModule(boolean nativeImage, Function<Flyway, T> operation) throws Exception {
        EmbeddedDatabase database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2).build();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {temp.toUri().toURL()},
                getClass().getClassLoader())) {
            DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
            factory.setBeanClassLoader(loader);
            factory.registerSingleton("dataSource", database);
            var runner = FlywayModulesAutoConfiguration.ModuleFlyway.createForRuntime("sample", null, null,
                    factory, new StandardEnvironment(), nativeImage);
            Flyway module = (Flyway) ReflectionTestUtils.getField(runner, "flyway");
            assertNotNull(module);
            return operation.apply(module);
        } finally {
            database.shutdown();
        }
    }

    private void module(String source, boolean nativeImage) throws Exception {
        Fixtures.resource(temp, "db/modules/sample/nested/V1__marker.sql",
                "create table sample_marker (id integer); insert into sample_marker values (7);");
        Fixtures.resource(temp, "db/modules/other/V2__other.sql", "this must never run");
        ResourceProvider hostProvider = new ResourceProvider() {
            @Override
            public LoadableResource getResource(String name) {
                throw new AssertionError("module must not use the host resource provider");
            }

            @Override
            public Collection<LoadableResource> getResources(String prefix, String[] suffixes) {
                throw new AssertionError("module must not use the host resource provider");
            }
        };
        EmbeddedDatabase database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2).build();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {temp.toUri().toURL()},
                getClass().getClassLoader())) {
            DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
            factory.setBeanClassLoader(loader);
            factory.registerSingleton("dataSource", database);
            Flyway host = Flyway.configure(loader).dataSource(database).resourceProvider(hostProvider).load();
            factory.registerSingleton("hostFlyway", host);
            var runner = FlywayModulesAutoConfiguration.ModuleFlyway.createForRuntime("sample",
                    source.equals("own") ? "dataSource" : null, source.equals("host") ? "hostFlyway" : null,
                    factory, new StandardEnvironment(), nativeImage);
            Flyway module = (Flyway) ReflectionTestUtils.getField(runner, "flyway");
            assertNotNull(module);
            ResourceProvider provider = module.getConfiguration().getResourceProvider();
            if (nativeImage) {
                assertNotNull(provider, "native module Flyway must bypass its classpath scanner");
                assertNotSame(hostProvider, provider);
            } else {
                assertNull(provider);
            }
            runner.afterPropertiesSet();
            assertEquals(7, new JdbcTemplate(database).queryForObject("select id from sample_marker", Integer.class));
            assertEquals(1, module.info().applied().length);
            assertSame(hostProvider, host.getConfiguration().getResourceProvider());
        } finally {
            database.shutdown();
        }
    }
}
