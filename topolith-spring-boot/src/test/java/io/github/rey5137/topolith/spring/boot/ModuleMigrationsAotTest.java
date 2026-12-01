package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;

import liquibase.integration.spring.SpringLiquibase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@CompileWithForkedClassLoader
public class ModuleMigrationsAotTest {
    @TempDir
    Path temp;

    @Test
    void ac_aot_15_flyway_runs_generated_migrations_and_none_has_no_runner() throws IOException {
        generated("flyway", false);
    }

    @Test
    void ac_aot_15_flyway_inherits_the_host_runner_at_aot_runtime() throws IOException {
        generated("flyway", true);
    }

    @Test
    void ac_aot_15_liquibase_runs_generated_migrations_and_none_has_no_runner() throws IOException {
        generated("liquibase", false);
    }

    @Test
    void ac_aot_15_liquibase_inherits_the_host_runner_at_aot_runtime() throws IOException {
        generated("liquibase", true);
    }

    private void generated(String tool, boolean hostRunner) throws IOException {
        Path buildRoot = Fixtures.dir(temp, "build");
        for (String id : List.of("sample", "dormant")) {
            Path moduleRoot = Fixtures.dir(buildRoot, id);
            String packageName = "com.example." + id;
            Fixtures.module(moduleRoot, id, packageName, List.of());
            ModuleDeclarationsAotTest.declaration(moduleRoot, packageName, id, Set.of());
            String marker = id + "_marker";
            if (tool.equals("flyway")) {
                Fixtures.resource(moduleRoot, "db/modules/" + id + "/V1__marker.sql",
                        "create table " + marker + " (id integer); insert into " + marker + " values (7);");
            } else {
                Fixtures.resource(moduleRoot, "db/modules/" + id + "/db.changelog-master.yaml", """
                        databaseChangeLog:
                          - changeSet:
                              id: marker
                              author: sample
                              changes:
                                - createTable:
                                    tableName: %s
                                    columns:
                                      - column: {name: id, type: int}
                                - insert:
                                    tableName: %s
                                    columns:
                                      - column: {name: id, valueNumeric: 7}
                        """.formatted(marker, marker));
            }
        }
        Map<String, Object> settings = Map.of("topolith.modules.sample.mode", "internal",
                "topolith.modules.dormant.mode", "none", "spring.cloud.refresh.enabled", "false",
                "test.host-runner", hostRunner ? tool : "none");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(
                buildRoot.resolve("sample"), buildRoot.resolve("dormant"));
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", settings));
            build.register(Database.class, Host.class);
            TestGenerationContext generation = new TestGenerationContext(ModuleMigrationsAotTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            Path runtimeRoot = Files.move(buildRoot, temp.resolve("runtime"));
            try (Fixtures.RecordingLoader runtimeLoader = new Fixtures.RecordingLoader(
                    runtimeRoot.resolve("sample"), runtimeRoot.resolve("dormant"))) {
                TestCompiler.forSystem().with(generation).compile(compiled -> {
                    new ApplicationContextRunner(GenericApplicationContext::new).withClassLoader(runtimeLoader)
                            .withInitializer(runtime -> {
                                runtime.getEnvironment().getPropertySources()
                                        .addFirst(new MapPropertySource("runtime", settings));
                                ApplicationContextInitializer<GenericApplicationContext> generated =
                                        compiled.getInstance(ApplicationContextInitializer.class, initializer);
                                generated.initialize((GenericApplicationContext) runtime);
                            }).run(runtime -> {
                                assertNull(runtime.getStartupFailure(), () -> "" + runtime.getStartupFailure());
                                String name = "topolith." + tool + ".sample";
                                assertTrue(runtime.containsBean(name));
                                var definition = runtime.getBeanFactory().getMergedBeanDefinition(name);
                                assertFalse(((org.springframework.beans.factory.support.AbstractBeanDefinition)
                                        definition).isDefaultCandidate());
                                if (hostRunner) {
                                    assertTrue(List.of(definition.getDependsOn()).contains(
                                            tool.equals("flyway") ? "flywayInitializer" : "liquibase"));
                                }
                                for (String runner : List.of("flyway", "liquibase")) {
                                    assertFalse(runtime.containsBean("topolith." + runner + ".dormant"));
                                }
                                JdbcTemplate jdbc = new JdbcTemplate(runtime.getBean(DataSource.class));
                                assertEquals(7, jdbc.queryForObject("select id from sample_marker", Integer.class));
                                assertEquals(0, jdbc.queryForObject("select count(*) from information_schema.tables "
                                        + "where table_name = 'DORMANT_MARKER'", Integer.class));
                                String history = tool.equals("flyway") ? "\"flyway_schema_history_sample\""
                                        : "databasechangelog_sample";
                                assertEquals(1, jdbc.queryForObject("select count(*) from " + history
                                        + (tool.equals("flyway") ? " where \"version\" = '1'" : ""), Integer.class));
                                assertEquals(Map.of(runtimeRoot.resolve("sample").toFile().toURI().toString(), "sample",
                                                runtimeRoot.resolve("dormant").toFile().toURI().toString(), "dormant"),
                                        runtime.getBean(TopologyResolver.RESOLUTION_BEAN,
                                                TopologyResolver.Resolution.class).rootOwners());
                            });
                });
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import({TopolithAutoConfiguration.class, FlywayModulesAutoConfiguration.class,
            LiquibaseModulesAutoConfiguration.class})
    public static class Host {
    }

    @Configuration(proxyBeanMethods = false)
    public static class Database {
        @Bean(destroyMethod = "shutdown")
        public EmbeddedDatabase dataSource() {
            return new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        }

        @Bean
        @ConditionalOnProperty(name = "test.host-runner", havingValue = "flyway")
        public Flyway flyway(DataSource dataSource) {
            return Flyway.configure().dataSource(dataSource).locations("classpath:db/host").load();
        }

        @Bean
        @ConditionalOnProperty(name = "test.host-runner", havingValue = "flyway")
        public FlywayMigrationInitializer flywayInitializer(Flyway flyway) {
            return new FlywayMigrationInitializer(flyway);
        }

        @Bean
        @ConditionalOnProperty(name = "test.host-runner", havingValue = "liquibase")
        public SpringLiquibase liquibase(DataSource dataSource) {
            SpringLiquibase liquibase = new SpringLiquibase();
            liquibase.setDataSource(dataSource);
            liquibase.setChangeLog("classpath:db/host/master.yaml");
            liquibase.setShouldRun(false);
            return liquibase;
        }
    }
}
