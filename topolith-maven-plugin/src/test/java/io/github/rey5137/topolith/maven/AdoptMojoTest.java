package io.github.rey5137.topolith.maven;

import liquibase.Scope;
import liquibase.changelog.FastCheckService;
import liquibase.integration.spring.SpringLiquibase;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.DependencyManagement;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.Resource;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.flywaydb.core.Flyway;
import org.h2.api.ErrorCode;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.springframework.core.io.DefaultResourceLoader;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import javax.tools.ToolProvider;
import java.io.StringReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AdoptMojoTest {
    @TempDir Path temp;

    @Test
    void ac_adopt_20_history_is_written_and_rewritten_on_tl0097() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.dialect = "h2";
        mojo.api = "example.missing";
        writeResource("db/modules/acct/V1__init.sql", "create table acct(id int);\n");

        var failure = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(failure.getMessage().contains("TL0097"), failure.toString());
        Path history = output("acct-history.sql");
        String sql = Files.readString(history);
        assertTrue(sql.contains("CREATE TABLE \"flyway_schema_history_acct\""), sql);
        Files.writeString(history, "stale\n");
        assertThrows(MojoFailureException.class, mojo::execute);
        assertEquals(sql, Files.readString(history));

        mojo.dialect = null;
        expectDiagnostic(mojo, "TL0097", "example.missing");
        assertFalse(Files.exists(history));
    }

    @ParameterizedTest
    @CsvSource({
        "spring.flyway.locations, '${FLYWAY_LOCATIONS:classpath:db/migration}'",
        "spring.flyway.locations[1], 'classpath:db/extra,${FLYWAY_LOCATIONS:classpath:db/migration}'",
        "spring.liquibase.change-log, '${CHANGELOG:classpath:db/changelog/db.changelog-master.yaml}'"
    })
    void ac_adopt_10_ac_adopt_21_unresolved_locations_block_moves_and_fail_on_todo(String key, String location)
            throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        mojo.failOn = "todo";
        String script = "db/migration/V1__init.sql";
        String sql = "create table acct(id int);\n";
        writeResource(script, sql);
        if (location.startsWith("classpath:db/extra,")) writeResource("db/extra/V2__extra.sql", sql);
        writeResource("application.properties", key + "=" + location + "\n");
        Path history = output("acct-history.sql");
        write(history, "stale\n");

        expectDiagnostic(mojo, "TL0099", "5 Migrations");

        String json = Files.readString(output("acct.json"));
        assertTrue(json.contains("\"kind\": \"migration-location\""), json);
        assertTrue(json.contains("\"location\": \"" + location + "\""), json);
        assertEquals(sql, Files.readString(resource(script, false)));
        assertFalse(Files.exists(resource("db/modules/acct", false)));
        assertFalse(Files.exists(history));
        assertTrue(Files.readString(descriptor()).contains("@TopolithModule(id = \"acct\""));
    }

    @Test
    void ac_adopt_03_unbound_goal_writes_only_reports_on_legacy_tree() throws Exception {
        assertTrue(AdoptMojo.class.isAnnotationPresent(io.github.rey5137.topolith.core.Incubating.class));
        try (var stream = AdoptMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var descriptor = factory.newDocumentBuilder().parse(stream);
            var xpath = XPathFactory.newInstance().newXPath();
            String goal = "/plugin/mojos/mojo[goal='adopt']/";
            assertEquals("", xpath.evaluate(goal + "phase", descriptor));
            assertEquals("runtime", xpath.evaluate(goal + "requiresDependencyResolution", descriptor));
            for (String property : List.of("module", "adopt.api", "adopt.fail-on", "adopt.apply", "adopt.dialect")) {
                assertEquals("${topolith." + property + "}",
                        xpath.evaluate(goal + "configuration/*[text()='${topolith." + property + "}']", descriptor));
            }
            assertEquals("none", xpath.evaluate(goal + "configuration/failOn/@default-value", descriptor));
            assertEquals("false", xpath.evaluate(goal + "configuration/apply/@default-value", descriptor));
        }
        AdoptMojo mojo = fixture(true, true);
        mojo.dialect = "h2";
        String migration = "create table account(id int);\n";
        Path source = temp.resolve("src/main/resources/db/migration/V1__init.sql");
        write(source, migration);
        write(classes().resolve("db/migration/V1__init.sql"), migration);
        write(temp.resolve("pom.xml"), "legacy pom\n");
        var before = outsideTarget();

        mojo.execute();

        try (var files = Files.list(output(""))) {
            assertEquals(List.of("acct.json", "acct.md"), files.map(p -> p.getFileName().toString()).sorted().toList());
        }
        assertEquals(before, outsideTarget());
        assertTrue(Files.readString(output("acct.md")).contains("adopt-version: 1"));
        assertTrue(Files.readString(output("acct.json")).contains("\"adopt-version\": 1"));
    }

    @Test
    void ac_adopt_03_pom_packaging_skips_and_missing_classes_give_compile_hint() throws Exception {
        AdoptMojo root = fixture(false, false);
        root.project.setPackaging("pom");
        root.module = null;
        root.execute();
        assertFalse(Files.exists(output("")));
        root.project.setPackaging("jar");
        root.module = "acct";
        var failure = assertThrows(MojoFailureException.class, root::execute);
        assertTrue(failure.getMessage().contains("mvn compile topolith:adopt"), failure.getMessage());
        assertFalse(Files.exists(output("")));
    }

    @Test
    void ac_adopt_03_non_owner_names_the_owner_and_writes_nothing() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        var owner = project("acct-service", temp.resolve("runner/target/classes"));
        mojo.session.setProjects(List.of(mojo.project, owner));
        mojo.apply = true;
        var log = new ArrayList<String>();
        mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
            @Override
            public void info(CharSequence message) {
                log.add(message.toString());
            }
        });
        Path source = resource("db/migration/V1__init.sql", false);
        writeResource("db/migration/V1__init.sql", "create table account(id int);\n");
        var before = outsideTarget();

        mojo.execute();

        assertTrue(log.stream().anyMatch(line -> line.contains("Skipping adoption report")
                && line.contains("acct-service")), log.toString());
        mojo.module = "invalid/module";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("topolith.module"));
        mojo.module = "acct";
        mojo.failOn = "invalid";
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("fail-on"));
        mojo.failOn = "none";
        mojo.classesDirectory = temp.resolve("missing-classes").toFile();
        assertTrue(assertThrows(MojoFailureException.class, mojo::execute).getMessage().contains("compile"));
        assertFalse(Files.exists(output("")));
        assertTrue(Files.isRegularFile(source));
        assertEquals(before, outsideTarget());
    }

    @Test
    void ac_adopt_04_ac_adopt_17_unresolved_module_and_contract_candidates_have_tl0097() throws Exception {
        AdoptMojo mojo = fixture(false, false);
        Files.createDirectories(classes());
        expectDiagnostic(mojo, "TL0097", "Cannot identify the root package for module 'acct'", "Candidates: []");
        type("example/acct/App", "Lorg/springframework/boot/autoconfigure/SpringBootApplication;");
        expectDiagnostic(mojo, "TL0097", "contract package", "Candidates: []");
        type("example/acct/api/Contract", null);
        type("example/acct/other/api/Contract", null);
        expectDiagnostic(mojo, "TL0097", "Candidates: [example.acct.api, example.acct.other.api]");
        mojo.api = "example.acct.missing";
        expectDiagnostic(mojo, "TL0097", "Contract package 'example.acct.missing' holds no class");
        mojo.api = "example.acct.other.api";
        mojo.execute();
        assertTrue(Files.readString(output("acct.json")).contains("\"api-package\": \"example.acct.other.api\""));
    }

    @Test
    void ac_adopt_05_ac_adopt_17_only_todo_steps_fail_with_tl0099_after_writing_reports() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        write(classes().resolve("application.properties"), "acct.timeout=1\n");
        mojo.execute();
        assertTrue(Files.readString(output("acct.json")).contains("\"diagnostics\": []"));

        mojo.failOn = "todo";
        expectDiagnostic(mojo, "TL0099", "Adoption steps TODO: 2 Descriptor, 3 Configuration.");

        Files.delete(classes().resolve("application.properties"));
        type("example/acct/package-info", "Lio/github/rey5137/topolith/annotation/TopolithModule;");
        var rebuilt = project("acct", classes());
        enableApiVersion(rebuilt);
        mojo.project = rebuilt;
        mojo.session.setProjects(List.of(rebuilt));
        mojo.execute();
        String json = Files.readString(output("acct.json"));
        assertTrue(json.contains("\"diagnostics\": []") && json.contains("NOT_APPLICABLE"), json);
        assertFalse(json.contains("\"status\": \"TODO\""), json);
    }

    @Test
    void ac_adopt_20_history_uses_resolved_driver_and_override_and_is_deterministic() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        write(classes().resolve("db/modules/acct/V1__init.sql"), "create table account(id int);\n");
        var h2 = artifact("com.h2database", "h2");
        mojo.project.setArtifacts(Set.of(h2));
        mojo.execute();
        Path history = output("acct-history.sql");
        String sql = Files.readString(history);
        assertTrue(sql.contains("CREATE TABLE \"flyway_schema_history_acct\""), sql);
        assertTrue(sql.contains("\"installed_rank\" INT "), sql);
        assertTrue(sql.contains("INSERT INTO \"flyway_schema_history_acct\" SELECT * FROM \"flyway_schema_history\";"),
                sql);
        mojo.execute();
        assertEquals(sql, Files.readString(history));

        Path driver = temp.resolve("driver.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(driver))) {
            jar.putNextEntry(new JarEntry("META-INF/services/java.sql.Driver"));
            jar.write("example.Driver\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        var unknown = artifact("example", "driver");
        unknown.setFile(driver.toFile());
        mojo.project.setArtifacts(Set.of(h2, unknown));
        mojo.execute();
        assertFalse(Files.exists(history));
        assertTrue(Files.readString(output("acct.json")).contains("-Dtopolith.adopt.dialect"));

        mojo.dialect = "postgresql";
        mojo.execute();
        assertTrue(Files.readString(history).contains("\"installed_rank\" INTEGER "));
    }

    @Test
    void ac_adopt_04_ignores_boot_applications_in_runtime_dependencies() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        Path dependencyOutput = temp.resolve("target/dependency-classes");
        String name = "example/other/App";
        type(dependencyOutput, name, "Lorg/springframework/boot/autoconfigure/SpringBootApplication;");
        Path dependency = temp.resolve("target/dependency.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(dependency))) {
            jar.putNextEntry(new JarEntry(name + ".class"));
            Files.copy(dependencyOutput.resolve(name + ".class"), jar);
            jar.closeEntry();
        }
        mojo.runtimeClasspathElements = List.of(dependency.toString());

        mojo.execute();

        String json = Files.readString(output("acct.json"));
        assertTrue(json.contains("\"diagnostics\": []"), json);
        assertTrue(json.contains("\"api-package\": \"example.acct.api\""), json);
        assertTrue(json.contains("\"package\": \"example.acct\""), json);
    }

    @Test
    void ac_adopt_03_effective_reactor_supplies_output_main_and_platform_versions() throws Exception {
        AdoptMojo mojo = fixture(false, true);
        Path apiOutput = temp.resolve("target/api-classes");
        Files.createDirectories(apiOutput.resolve("example/acct/api"));
        Path contract = classes().resolve("example/acct/api/Contract.class");
        Files.move(contract, apiOutput.resolve("example/acct/api/Contract.class"));
        type("example/acct/App", null);
        var boot = new Plugin();
        boot.setGroupId("org.springframework.boot");
        boot.setArtifactId("spring-boot-maven-plugin");
        boot.setConfiguration(configuration("mainClass", "example.acct.App"));
        var repackage = new org.apache.maven.model.PluginExecution();
        repackage.addGoal("repackage");
        boot.addExecution(repackage);
        mojo.project.getBuild().addPlugin(boot);
        manageBoot(mojo.project, "3.0.0");
        mojo.project.getProperties().setProperty("spring.config.name", "legacy");
        write(classes().resolve("legacy.properties"), "acct.timeout=1\n");
        var contracts = project("acct-api", apiOutput);
        var bom = project("topolith-bom", null);
        bom.setPackaging("pom");
        manageBoot(bom, "4.0.0");
        mojo.session.setProjects(List.of(bom, contracts, mojo.project));

        mojo.execute();

        String json = Files.readString(output("acct.json"));
        for (String expected : List.of("example.acct.api", "library-and-runner", "boot-major", "legacy.properties")) {
            assertTrue(json.contains(expected), json);
        }
    }

    private AdoptMojo fixture(boolean app, boolean contract) throws Exception {
        if (app) type("example/acct/App", "Lorg/springframework/boot/autoconfigure/SpringBootApplication;");
        if (contract) type("example/acct/api/Contract", null);
        AdoptMojo mojo = new AdoptMojo();
        mojo.project = project("acct", classes());
        mojo.session = new MavenSession(null, null, new DefaultMavenExecutionRequest(),
                new DefaultMavenExecutionResult());
        mojo.session.setProjects(List.of(mojo.project));
        mojo.plugin = new PluginDescriptor();
        mojo.plugin.setGroupId(mojo.project.getGroupId());
        mojo.plugin.setVersion(mojo.project.getVersion());
        mojo.classesDirectory = classes().toFile();
        mojo.runtimeClasspathElements = List.of();
        mojo.buildDirectory = temp.resolve("target").toFile();
        mojo.module = "acct";
        Path sources = temp.resolve("src/main/java");
        mojo.project.getBuild().setSourceDirectory(sources.toString());
        mojo.project.addCompileSourceRoot(sources.toString());
        if (app) write(sources.resolve("example/acct/App.java"), "package example.acct; class App {}\n");
        var resources = new Resource();
        resources.setDirectory(resource("", false).toString());
        mojo.project.getBuild().addResource(resources);
        return mojo;
    }

    @Test
    void ac_adopt_13_ac_adopt_14_apply_moves_two_tools_and_skips_done_targets_after_clean_compile() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        String config = "spring.flyway.locations=classpath:db/legacy,classpath:db/extra\n"
                + "spring.liquibase.change-log=classpath:old/root.yaml\n";
        String master = """
                databaseChangeLog:
                  - include:
                      file: nested/change.sql
                      relativeToChangelogFile: true
                """;
        var scripts = java.util.Map.of("db/legacy/V1__init.sql", "create table account(id int);\n",
                "db/legacy/V1__init.sql.conf", "executeInTransaction=false\n",
                "db/extra/V2__new.sql", "create table other(id int);\n", "old/root.yaml", master,
                "old/nested/change.sql",
                "--liquibase formatted sql\n--changeset acct:1\ncreate table audit(id int);\n");
        for (var script : scripts.entrySet()) writeResource(script.getKey(), script.getValue());
        writeResource("application.properties", config);
        Path pom = temp.resolve("pom.xml");
        write(pom, "legacy pom\n");
        Path appClass = classes().resolve("example/acct/App.class");
        byte[] originalClass = Files.readAllBytes(appClass);

        var log = new ArrayList<CharSequence>();
        mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
            @Override
            public void info(CharSequence message) {
                log.add(message);
            }
        });
        mojo.execute();
        assertTrue(log.stream().anyMatch(line -> line.toString().contains("mvn clean compile topolith:adopt")));

        Path descriptor = descriptor();
        assertTrue(Files.readString(descriptor).contains("@TopolithModule(id = \"acct\", api = \"example.acct.api\")"));
        assertEquals("legacy pom\n", Files.readString(pom));
        assertEquals(config, Files.readString(resource("application.properties", false)));
        assertArrayEquals(originalClass, Files.readAllBytes(appClass));
        var destinations = java.util.Map.of("db/legacy/V1__init.sql", "V1__init.sql", "db/extra/V2__new.sql",
                "V2__new.sql", "db/legacy/V1__init.sql.conf", "V1__init.sql.conf",
                "old/root.yaml", "db.changelog-master.yaml",
                "old/nested/change.sql", "nested/change.sql");
        for (var entry : destinations.entrySet()) {
            assertFalse(Files.exists(resource(entry.getKey(), false)));
            assertEquals(scripts.get(entry.getKey()), Files.readString(resource("db/modules/acct/" + entry.getValue(),
                    false)));
            assertEquals(scripts.get(entry.getKey()), Files.readString(resource(entry.getKey(), true)));
        }
        String sql = Files.readString(output("acct-history.sql"));
        var first = outsideTarget();
        var stale = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(stale.getMessage().contains("TL0098"), stale.toString());
        assertEquals(first, outsideTarget());

        // Simulate clean compile because incremental compile leaves the old resources in target/classes.
        String annotationPath = Path.of(io.github.rey5137.topolith.annotation.TopolithModule.class
                .getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-classpath",
                annotationPath, "-d", classes().toString(), descriptor.toString()));
        for (var entry : destinations.entrySet()) {
            Files.delete(resource(entry.getKey(), true));
            write(resource("db/modules/acct/" + entry.getValue(), true), scripts.get(entry.getKey()));
        }
        mojo.execute();
        String json = Files.readString(output("acct.json"));
        assertTrue(json.contains("The annotation processor has no API version."), json);
        assertFalse(json.contains("Move under db/modules/acct"), json);
        assertEquals(first, outsideTarget());
        assertEquals(sql, Files.readString(output("acct-history.sql")));
    }

    @Test
    void ac_adopt_17_conflicts_refuse_both_changes_and_report_tl0098() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        writeResource("db/migration/V1__init.sql", "create table account(id int);\n");
        write(descriptor(), "package example.acct;\n");
        var before = outsideTarget();
        expectDiagnostic(mojo, "TL0098", "example/acct/package-info.java");
        assertEquals(before, outsideTarget());

        Files.delete(descriptor());
        write(resource("db/modules/acct/V1__init.sql", false), "create table other(id int);\n");
        before = outsideTarget();
        expectDiagnostic(mojo, "TL0098", "db/modules/acct/V1__init.sql");
        assertEquals(before, outsideTarget());
        assertFalse(Files.exists(descriptor()));

        // A leftover compiled copy cannot make an unrelated destination a successful retry.
        Files.delete(resource("db/migration/V1__init.sql", false));
        before = outsideTarget();
        expectDiagnostic(mojo, "TL0098", "db/modules/acct/V1__init.sql");
        assertEquals(before, outsideTarget());
        assertFalse(Files.exists(descriptor()));
    }

    @Test
    void ac_adopt_14_flyway_sidecar_destination_is_preflighted() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        writeResource("db/migration/V1__init.sql", "create table acct(id int);\n");
        write(resource("db/migration/V1__init.sql.conf", false), "executeInTransaction=false\n");
        write(resource("db/modules/acct/V1__init.sql.conf", false), "executeInTransaction=true\n");
        var before = outsideTarget();
        expectDiagnostic(mojo, "TL0098", "db/modules/acct/V1__init.sql.conf");
        assertEquals(before, outsideTarget());
        assertFalse(Files.exists(descriptor()));
    }

    @Test
    void ac_adopt_13_classpath_root_changelog_moves_only_its_references() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        String config = "spring.liquibase.change-log=classpath:payment.yaml\n";
        String master = """
                databaseChangeLog:
                  - include:
                      file: db/changelog/changes.sql
                      relativeToChangelogFile: true
                """;
        String changes = "--liquibase formatted sql\n--changeset acct:1\ncreate table acct(id int);\n";
        writeResource("application.properties", config);
        writeResource("static/index.html", "<p>Payments</p>\n");
        writeResource("payment.yaml", master);
        writeResource("db/changelog/changes.sql", changes);

        mojo.execute();

        assertEquals(config, Files.readString(resource("application.properties", false)));
        assertEquals("<p>Payments</p>\n", Files.readString(resource("static/index.html", false)));
        assertEquals(master, Files.readString(resource("db/modules/acct/db.changelog-master.yaml", false)));
        assertEquals(changes, Files.readString(resource("db/modules/acct/db/changelog/changes.sql", false)));
        assertFalse(Files.exists(resource("payment.yaml", false)));
        assertFalse(Files.exists(resource("db/changelog/changes.sql", false)));
        assertFalse(Files.exists(resource("db/modules/acct/application.properties", false)));
        assertFalse(Files.exists(resource("db/modules/acct/static", false)));
    }

    @Test
    void ac_adopt_13_ac_adopt_14_liquibase_moves_tree_and_runs_relative_sql_file() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        String master = "db.changelog-master.yaml";
        String payload = "payload/init.sql";
        String sql = "create table acct(id int);\ninsert into acct values (7);\n";
        writeResource("db/changelog/" + master, """
                databaseChangeLog:
                  - changeSet:
                      id: 1
                      author: acct
                      changes:
                        - sqlFile:
                            path: payload/init.sql
                            relativeToChangelogFile: true
                """);
        writeResource("db/changelog/" + payload, sql);
        write(resource("db/changelog/payload/notes.txt", false), "source-only file\n");
        Path target = resource("db/modules/acct/" + payload, false);
        write(target, "existing file\n");
        var before = outsideTarget();
        expectDiagnostic(mojo, "TL0098", "db/modules/acct/" + payload);
        assertEquals(before, outsideTarget());
        assertFalse(Files.exists(descriptor()));

        Files.delete(target);
        applyAndCompileResources(mojo);
        assertEquals(sql, Files.readString(target));
        assertFalse(Files.exists(resource("db/changelog/" + payload, false)));
        assertEquals("source-only file\n", Files.readString(resource("db/changelog/payload/notes.txt", false)));
        assertFalse(Files.exists(resource("db/modules/acct/payload/notes.txt", false)));
        var source = database("liquibase-payload");
        try (var connection = source.getConnection(); var loader = resourceLoader()) {
            liquibase(source, loader, "classpath:db/modules/acct/" + master, "databasechangelog_acct",
                    "databasechangeloglock_acct").afterPropertiesSet();
            assertEquals(List.of("7"), query(connection, "select id from acct"));
        }
    }

    @Test
    void ac_adopt_21_apply_skips_sql_file_with_a_classpath_reference() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.failOn = "none";
        mojo.dialect = "h2";
        String master = "db/changelog/db.changelog-master.yaml";
        String payload = "db/changelog/init.sql";
        writeResource(master, """
                databaseChangeLog:
                  - changeSet:
                      id: 1
                      author: acct
                      changes:
                        - sqlFile:
                            path: db/changelog/init.sql
                            relativeToChangelogFile: false
                """);
        writeResource(payload, "create table acct(id int);\n");
        var before = outsideTarget();

        mojo.execute();

        assertSkippedStep(5, "references", master, "sqlFile " + payload);
        assertTrue(Files.readString(descriptor()).contains("@TopolithModule(id = \"acct\""));
        String added = temp.relativize(descriptor()) + "\n" + Files.readString(descriptor());
        assertEquals(before, outsideTarget().stream().filter(entry -> !entry.equals(added)).toList());
        assertFalse(Files.exists(resource("db/modules/acct", false)));
        assertFalse(Files.exists(output("acct-history.sql")));

        var after = outsideTarget();
        mojo.execute();
        assertEquals(after, outsideTarget());
        assertSkippedStep(5, "references", master, "sqlFile " + payload);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void ac_adopt_21_apply_resolves_a_prefixed_migration_source(int destinationRoots) throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.failOn = "none";
        mojo.dialect = "h2";
        var resources = mojo.project.getBuild().getResources();
        String config = "spring.flyway.locations=classpath:legacy/db/migration\n";
        var configResource = resources.getFirst();
        configResource.setTargetPath("config");
        write(resource("application.properties", false), config);
        write(resource("config/application.properties", true), config);
        var legacy = new Resource();
        Path legacyRoot = temp.resolve("src/legacy/resources");
        legacy.setDirectory(legacyRoot.toString());
        legacy.setTargetPath("legacy");
        resources.add(legacy);
        for (int i = 0; i < destinationRoots; i++) {
            var root = new Resource();
            root.setDirectory(temp.resolve("src/resources-" + i).toString());
            resources.add(root);
        }
        String script = "V1__init.sql";
        String sql = "create table acct(id int);\n";
        Path source = legacyRoot.resolve("db/migration/" + script);
        String target = "db/modules/acct/" + script;
        write(source, sql);
        write(resource("legacy/db/migration/" + script, true), sql);
        if (destinationRoots == 2) {
            write(temp.resolve("src/resources-0").resolve(target), "create table other(id int);\n");
        }
        var before = outsideTarget();

        mojo.execute();

        assertTrue(Files.readString(descriptor()).contains("@TopolithModule(id = \"acct\""));
        assertTrue(Files.isRegularFile(output("acct.md")));
        assertTrue(Files.readString(output("acct.json")).contains("\"diagnostics\": []"));
        if (destinationRoots == 1) {
            assertEquals(sql, Files.readString(temp.resolve("src/resources-0").resolve(target)));
            assertFalse(Files.exists(source));
            assertTrue(Files.isRegularFile(output("acct-history.sql")));
        } else {
            assertSkippedStep(5, "targets", target);
            String added = temp.relativize(descriptor()) + "\n" + Files.readString(descriptor());
            assertEquals(before, outsideTarget().stream().filter(entry -> !entry.equals(added)).toList());
            assertFalse(Files.exists(output("acct-history.sql")));
        }
    }

    @Test
    void ac_adopt_21_apply_skips_sql_file_with_a_placeholder_reference() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.failOn = "none";
        mojo.dialect = "h2";
        String master = "db/changelog/db.changelog-master.yaml";
        String changelog = """
                databaseChangeLog:
                  - property:
                      name: payload
                      value: changes/init.sql
                  - changeSet:
                      id: 1
                      author: acct
                      changes:
                        - sqlFile:
                            path: ${payload}
                            relativeToChangelogFile: true
                """;
        String payload = "db/changelog/changes/init.sql";
        String sql = "create table acct(id int);\n";
        writeResource(master, changelog);
        writeResource(payload, sql);

        mojo.execute();

        assertSkippedStep(5, "references", master, "sqlFile ${payload}");
        assertEquals(changelog, Files.readString(resource(master, false)));
        assertEquals(sql, Files.readString(resource(payload, false)));
        assertFalse(Files.exists(resource("db/modules/acct", false)));
        assertTrue(Files.readString(descriptor()).contains("@TopolithModule(id = \"acct\""));
        assertTrue(Files.isRegularFile(output("acct.md")));
    }

    @Test
    void ac_adopt_20_history_includes_placed_flyway_but_excludes_skipped_liquibase() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.failOn = "none";
        mojo.dialect = "h2";
        writeResource("db/modules/acct/V1__init.sql", "create table payment(id int);\n");
        String master = "db/changelog/db.changelog-master.yaml";
        String payload = "db/changelog/init.sql";
        writeResource(master, """
                databaseChangeLog:
                  - changeSet:
                      id: 1
                      author: acct
                      changes:
                        - sqlFile:
                            path: db/changelog/init.sql
                            relativeToChangelogFile: false
                """);
        writeResource(payload, "create table acct(id int);\n");

        mojo.execute();

        assertSkippedStep(5, "references", master, "sqlFile " + payload);
        String sql = Files.readString(output("acct-history.sql"));
        assertTrue(sql.contains("CREATE TABLE \"flyway_schema_history_acct\""), sql);
        assertTrue(sql.contains("INSERT INTO \"flyway_schema_history_acct\" SELECT * FROM \"flyway_schema_history\";"),
                sql);
        assertFalse(sql.contains("DATABASECHANGELOG"), sql);
        assertFalse(sql.contains("FILENAME"), sql);
    }

    @Test
    void ac_adopt_14_done_steps_skip_existing_targets() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.dialect = "h2";
        enableApiVersion(mojo.project);
        type("example/acct/package-info", "Lio/github/rey5137/topolith/annotation/TopolithModule;");
        write(descriptor(), "existing descriptor\n");
        writeResource("db/modules/acct/V1__init.sql", "create table account(id int);\n");
        var before = outsideTarget();
        mojo.execute();
        assertEquals(before, outsideTarget());
        assertTrue(Files.readString(output("acct.json")).contains("\"diagnostics\": []"));
    }

    @ParameterizedTest
    @CsvSource({"include, file, db/changelog/nested/changes.sql", "includeAll, path, db/changelog/nested"})
    void ac_adopt_21_apply_skips_migration_move_when_liquibase_include_needs_an_edit(
            String include, String property, String path) throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.apply = true;
        mojo.failOn = "none";
        mojo.dialect = "h2";
        Path customSources = temp.resolve("src/custom/java");
        Path customPackage = customSources.resolve("example/acct");
        Files.createDirectories(customPackage);
        Files.move(descriptor().resolveSibling("App.java"), customPackage.resolve("App.java"));
        Files.delete(descriptor().getParent());
        mojo.project.addCompileSourceRoot(customSources.toString());
        writeResource("db/changelog/db.changelog-master.yaml", """
                databaseChangeLog:
                  - %s:
                      %s: %s
                """.formatted(include, property, path));
        writeResource("db/changelog/nested/changes.sql", "--liquibase formatted sql\n");
        var before = outsideTarget();

        mojo.execute();

        assertSkippedStep(5, "db/changelog/db.changelog-master.yaml", include + " " + path);
        Path written = customPackage.resolve("package-info.java");
        assertTrue(Files.readString(written).contains("@TopolithModule(id = \"acct\""));
        String added = temp.relativize(written) + "\n" + Files.readString(written);
        assertEquals(before, outsideTarget().stream().filter(entry -> !entry.equals(added)).toList());
        assertFalse(Files.exists(resource("db/modules/acct", false)));
        assertFalse(Files.exists(output("acct-history.sql")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_adopt_13_ac_adopt_21_apply_resolves_only_the_selected_library_root(boolean ambiguous) throws Exception {
        AdoptMojo mojo = fixture(false, false);
        mojo.project.setArtifactId("acct-service");
        mojo.api = "example.acct.api";
        mojo.apply = true;
        mojo.failOn = "none";
        type("example/runner/App", "Lorg/springframework/boot/autoconfigure/SpringBootApplication;");
        Path runnerSource = temp.resolve("src/main/java/example/runner");
        write(runnerSource.resolve("App.java"), "package example.runner; class App {}\n");
        Path libraryOutput = temp.resolve("target/library-classes");
        type(libraryOutput, "example/acct/Account", null);
        type(libraryOutput, "example/acct/api/Contract", null);
        Path librarySources = temp.resolve("library/src/main/java");
        write(librarySources.resolve("example/acct/Account.java"), "package example.acct; class Account {}\n");
        if (ambiguous) type(libraryOutput, "example/other/Other", null);
        var library = project("acct-module", libraryOutput);
        library.addCompileSourceRoot(librarySources.toString());
        mojo.session.setProjects(List.of(library, mojo.project));

        mojo.execute();

        assertFalse(Files.exists(runnerSource.resolve("package-info.java")));
        Path descriptor = librarySources.resolve("example/acct/package-info.java");
        if (ambiguous) {
            assertFalse(Files.exists(descriptor));
            assertSkippedStep(2, "example.runner", "establishes ownership", "owning project");
        } else {
            assertTrue(Files.readString(descriptor).contains("package example.acct;"));
            assertTrue(Files.readString(descriptor).contains("example.acct.api"));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void ac_adopt_21_apply_skips_descriptor_for_a_dependency_library(int sourceRoots) throws Exception {
        AdoptMojo mojo = fixture(false, false);
        mojo.project.setArtifactId("acct-service");
        mojo.apply = true;
        mojo.failOn = "none";
        mojo.dialect = "h2";
        String moduleAnnotation = "Lio/github/rey5137/topolith/annotation/TopolithModule;";
        type("example/acct/package-info", moduleAnnotation);
        type("example/acct/Account", null);
        type("example/acct/api/Contract", null);
        Path library = temp.resolve("target/acct-module.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(library))) {
            for (String name : List.of("example/acct/package-info", "example/acct/Account",
                    "example/acct/api/Contract")) {
                String entry = name + ".class";
                jar.putNextEntry(new JarEntry(entry));
                Files.copy(classes().resolve(entry), jar);
                jar.closeEntry();
                Files.delete(classes().resolve(entry));
            }
        }
        mojo.runtimeClasspathElements = List.of(library.toString());
        write(temp.resolve("src/main/java/example/runner/Runner.java"), "package example.runner; class Runner {}\n");
        if (sourceRoots > 0) {
            type("example/acct/Local", null);
            write(descriptor().resolveSibling("Local.java"), "package example.acct; class Local {}\n");
        }
        if (sourceRoots > 1) {
            Path extraSources = temp.resolve("src/custom/java");
            mojo.project.addCompileSourceRoot(extraSources.toString());
            write(extraSources.resolve("example/acct/Extra.java"), "package example.acct; class Extra {}\n");
        }
        String migration = "create table account(id int);\n";
        writeResource("db/migration/V1__init.sql", migration);
        var before = outsideTarget();

        mojo.execute();

        String reason = switch (sourceRoots) {
            case 0 -> "No selected project";
            case 1 -> "No single selected project output";
            default -> "Multiple selected compile source roots";
        };
        assertSkippedStep(2, "example.acct", "owning project", reason);
        assertFalse(Files.exists(descriptor()));
        assertFalse(Files.exists(resource("db/migration/V1__init.sql", false)));
        assertEquals(migration, Files.readString(resource("db/modules/acct/V1__init.sql", false)));
        assertEquals(before.stream().map(entry -> entry.replace("db/migration/V1__init.sql\n",
                "db/modules/acct/V1__init.sql\n")).toList(), outsideTarget());
        assertTrue(Files.isRegularFile(output("acct-history.sql")));
    }

    private void assertSkippedStep(int step, String... findingText) throws Exception {
        String json = Files.readString(output("acct.json"));
        assertTrue(json.contains("\"diagnostics\": []"), json);
        int start = json.indexOf("\"step\": " + step + ",");
        assertTrue(start >= 0, json);
        int end = json.indexOf("\"step\": " + (step + 1) + ",", start);
        assertTrue(end > start, json);
        String jsonStep = json.substring(start, end);
        assertTrue(jsonStep.contains("\"status\": \"TODO\""), jsonStep);
        assertTrue(jsonStep.contains("\"kind\": \"apply-skipped\""), jsonStep);
        String markdown = Files.readString(output("acct.md")).replace("\\", "");
        for (String text : findingText) {
            assertTrue(jsonStep.contains(text), jsonStep);
            assertTrue(markdown.contains(text), markdown);
        }
    }

    @Test
    void ac_adopt_15_ac_adopt_20_flyway_copies_real_history_and_only_runs_the_new_script() throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.dialect = "h2";
        writeResource("db/migration/V1__init.sql", "create table acct(id int primary key);\n");
        writeResource("db/migration/V2__insert.sql", "insert into acct values (1);\n");
        writeResource("db/migration/R__view.sql", "create view acct_view as select id from acct;\n");
        var source = database("flyway");
        try (var connection = source.getConnection(); var loader = resourceLoader()) {
            assertEquals(3, Flyway.configure(loader).dataSource(source).locations("classpath:db/migration")
                    .load().migrate().migrationsExecuted);
            var oldScripts = query(connection, "select \"script\" from \"flyway_schema_history\""
                    + " order by \"installed_rank\"");
            applyAndCompileResources(mojo);
            String history = Files.readString(output("acct-history.sql"));
            RunScript.execute(connection, new StringReader(history));
            String moduleHistory = "select \"script\" from \"flyway_schema_history_acct\""
                    + " order by \"installed_rank\"";
            assertEquals(oldScripts, query(connection, moduleHistory));
            assertHistoryRerunFails(connection, history, "flyway_schema_history_acct");

            try (var moved = resourceLoader()) {
                var module = moduleFlyway(source, moved);
                module.validate();
                assertEquals(0, module.migrate().migrationsExecuted);
            }
            assertEquals(oldScripts, query(connection, moduleHistory));

            write(resource("db/modules/acct/V3__next.sql", true), "insert into acct values (2);\n");
            try (var next = resourceLoader()) {
                assertEquals(1, moduleFlyway(source, next).migrate().migrationsExecuted);
            }
            var expected = new ArrayList<>(oldScripts);
            expected.add("V3__next.sql");
            assertEquals(expected, query(connection, moduleHistory));
            assertEquals(List.of("1", "2"), query(connection, "select id from acct_view order by id"));
        }
    }

    @Test
    void ac_adopt_16_ac_adopt_20_liquibase_rewrites_both_filename_forms_and_only_runs_the_new_changeset()
            throws Exception {
        AdoptMojo mojo = fixture(true, true);
        mojo.dialect = "h2";
        String master = "db.changelog-master.yaml";
        writeResource("db/changelog/" + master, """
                databaseChangeLog:
                  - include:
                      file: changes.sql
                      relativeToChangelogFile: true
                """);
        String oldChanges = """
                --liquibase formatted sql
                --changeset acct:1
                create table acct(id int primary key);
                --changeset acct:2
                insert into acct values (1);
                """;
        writeResource("db/changelog/changes.sql", oldChanges);
        var source = database("liquibase");
        try (var connection = source.getConnection(); var loader = resourceLoader()) {
            liquibase(source, loader, "classpath:db/changelog/" + master, "databasechangelog",
                    "databasechangeloglock").afterPropertiesSet();
            // Model a database whose two changesets were recorded by runners using different path forms.
            try (var statement = connection.createStatement()) {
                assertEquals(1, statement.executeUpdate("update databasechangelog"
                        + " set filename = 'classpath:db/changelog/changes.sql' where id = '1'"));
            }
            assertEquals(List.of("classpath:db/changelog/changes.sql", "db/changelog/changes.sql"),
                    query(connection, "select filename from databasechangelog order by orderexecuted"));

            applyAndCompileResources(mojo);
            String history = Files.readString(output("acct-history.sql"));
            RunScript.execute(connection, new StringReader(history));
            String ids = "select id from databasechangelog_acct order by orderexecuted";
            String files = "select filename from databasechangelog_acct order by orderexecuted";
            String movedFile = "db/modules/acct/changes.sql";
            assertEquals(List.of(movedFile, movedFile), query(connection, files));
            assertHistoryRerunFails(connection, history, "DATABASECHANGELOG_ACCT");

            String moduleMaster = "classpath:db/modules/acct/" + master;
            try (var moved = resourceLoader()) {
                liquibase(source, moved, moduleMaster, "databasechangelog_acct", "databasechangeloglock_acct")
                        .afterPropertiesSet();
            }
            assertEquals(List.of("1", "2"), query(connection, ids));
            assertEquals(List.of("1"), query(connection, "select id from acct order by id"));

            String nextFile = "db/modules/acct/next.sql";
            write(resource(nextFile, true), "--liquibase formatted sql\n"
                    + "--changeset acct:3\ninsert into acct values (2);\n");
            Path movedMaster = resource("db/modules/acct/" + master, true);
            Files.writeString(movedMaster, """
                      - include:
                          file: next.sql
                          relativeToChangelogFile: true
                    """, StandardOpenOption.APPEND);
            try (var next = resourceLoader()) {
                // A later deployment starts with an empty Liquibase fast-check cache.
                Scope.getCurrentScope().getSingleton(FastCheckService.class).clearCache();
                liquibase(source, next, moduleMaster, "databasechangelog_acct", "databasechangeloglock_acct")
                        .afterPropertiesSet();
            }
            assertEquals(List.of("1", "2", "3"), query(connection, ids));
            assertEquals(List.of(movedFile, movedFile, nextFile), query(connection, files));
            assertEquals(List.of("1", "2"), query(connection, "select id from acct order by id"));
        }
    }

    private void applyAndCompileResources(AdoptMojo mojo) throws Exception {
        mojo.apply = true;
        mojo.execute();
        Path sources = resource("", false);
        // Simulate clean compile because incremental compile leaves the old resources in target/classes.
        try (var paths = Files.walk(classes().resolve("db"))) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) Files.delete(path);
        }
        try (var paths = Files.walk(sources)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                Path target = classes().resolve(sources.relativize(path));
                Files.createDirectories(target.getParent());
                Files.copy(path, target);
            }
        }
    }

    private URLClassLoader resourceLoader() throws Exception {
        return new URLClassLoader(new URL[]{classes().toUri().toURL()}, getClass().getClassLoader());
    }

    private static JdbcDataSource database(String name) {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + name);
        return source;
    }

    private static Flyway moduleFlyway(JdbcDataSource source, ClassLoader loader) {
        return Flyway.configure(loader).dataSource(source).locations("classpath:db/modules/acct")
                .table("flyway_schema_history_acct").baselineOnMigrate(true).baselineVersion("0").load();
    }

    private static SpringLiquibase liquibase(JdbcDataSource source, ClassLoader loader, String changelog,
                                             String history, String lock) {
        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(source);
        liquibase.setResourceLoader(new DefaultResourceLoader(loader));
        liquibase.setChangeLog(changelog);
        liquibase.setDatabaseChangeLogTable(history);
        liquibase.setDatabaseChangeLogLockTable(lock);
        return liquibase;
    }

    private static List<String> query(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            var values = new ArrayList<String>();
            while (rows.next()) values.add(rows.getString(1));
            return values;
        }
    }

    private static void assertHistoryRerunFails(Connection connection, String history, String table) {
        var failure = assertThrows(SQLException.class, () -> RunScript.execute(connection, new StringReader(history)));
        assertEquals(ErrorCode.TABLE_OR_VIEW_ALREADY_EXISTS_1, failure.getErrorCode(), failure.getMessage());
        assertTrue(failure.getMessage().contains(table), failure.getMessage());
    }

    private Path descriptor() { return temp.resolve("src/main/java/example/acct/package-info.java"); }

    private Path resource(String name, boolean compiled) {
        return (compiled ? classes() : temp.resolve("src/main/resources")).resolve(name);
    }

    private void writeResource(String name, String text) throws Exception {
        write(resource(name, false), text);
        write(resource(name, true), text);
    }

    private static MavenProject project(String id, Path output) {
        var project = new MavenProject();
        project.setGroupId("example");
        project.setArtifactId(id);
        project.setVersion("1");
        if (output != null) project.getBuild().setOutputDirectory(output.toString());
        return project;
    }

    private static void manageBoot(MavenProject project, String version) {
        var dependency = new Dependency();
        dependency.setGroupId("org.springframework.boot");
        dependency.setArtifactId("spring-boot");
        dependency.setVersion(version);
        var management = new DependencyManagement();
        management.addDependency(dependency);
        project.getModel().setDependencyManagement(management);
    }

    private static void enableApiVersion(MavenProject project) {
        var compiler = new Plugin();
        compiler.setArtifactId("maven-compiler-plugin");
        var config = new Xpp3Dom("configuration");
        var args = new Xpp3Dom("compilerArgs");
        config.addChild(args);
        var arg = new Xpp3Dom("arg");
        arg.setValue("-Atopolith.apiVersion=1");
        args.addChild(arg);
        compiler.setConfiguration(config);
        project.getBuild().addPlugin(compiler);
    }

    private static Xpp3Dom configuration(String key, String value) {
        var config = new Xpp3Dom("configuration");
        var child = new Xpp3Dom(key);
        child.setValue(value);
        config.addChild(child);
        return config;
    }

    private static DefaultArtifact artifact(String group, String id) {
        return new DefaultArtifact(group, id, "1", "runtime", "jar", null, new DefaultArtifactHandler("jar"));
    }

    private void expectDiagnostic(AdoptMojo mojo, String code, String... fragments) throws Exception {
        String message = assertThrows(MojoFailureException.class, mojo::execute).getMessage();
        assertTrue(message.startsWith(code + ": "), message);
        String json = Files.readString(output("acct.json"));
        String markdown = Files.readString(output("acct.md"));
        assertTrue(json.contains("\"code\": \"" + code + "\""), json);
        assertTrue(markdown.contains("diagnostics[0].code | " + code), markdown);
        if ("TL0097".equals(code)) assertTrue(json.contains("\"steps\": []"), json);
        for (String fragment : fragments) {
            assertTrue(message.contains(fragment), message);
            assertTrue(json.contains(fragment), json);
        }
    }

    private Path classes() { return temp.resolve("target/classes"); }

    private Path output(String name) { return temp.resolve("target/topolith/adopt").resolve(name); }

    private List<String> outsideTarget() throws Exception {
        try (var paths = Files.walk(temp)) {
            var files = paths.filter(Files::isRegularFile).filter(path -> !path.startsWith(temp.resolve("target")))
                    .sorted().toList();
            var snapshot = new java.util.ArrayList<String>();
            for (Path path : files) snapshot.add(temp.relativize(path) + "\n" + Files.readString(path));
            return snapshot;
        }
    }

    private void type(String name, String annotation) throws Exception {
        type(classes(), name, annotation);
    }

    private static void type(Path output, String name, String annotation) throws Exception {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        if (annotation != null) {
            var declaration = writer.visitAnnotation(annotation, true);
            if (name.endsWith("/package-info")) declaration.visit("id", "acct");
            declaration.visitEnd();
        }
        writer.visitEnd();
        Path target = output.resolve(name + ".class");
        Files.createDirectories(target.getParent());
        Files.write(target, writer.toByteArray());
    }

    private static void write(Path target, String value) throws Exception {
        Files.createDirectories(target.getParent());
        Files.writeString(target, value);
    }
}
