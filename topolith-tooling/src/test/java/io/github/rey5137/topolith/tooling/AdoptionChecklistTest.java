package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.AdoptionReport.Status;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AdoptionChecklistTest {
    private static final String ROOT = "example/payment/";
    private static final String BEAN = "Lorg/springframework/context/annotation/Bean;";
    private static final String DATA = "org/springframework/data/repository/";

    @TempDir Path temp;

    @Test
    void ac_adopt_06_identifies_a_split_boot_reactor_and_gives_a_legacy_application_its_target_layout()
            throws IOException {
        var report = fixture("legacy").analyze();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), report.steps().stream().map(Step::step).toList());
        var finding = onlyFinding(step(report, 1, Status.TODO));
        assertEvidence(finding, "module", "payment-module", "runner", "payment-service",
                "api", "payment-api", "class", "example.payment.PaymentApplication");
        assertTrue(finding.fix().contains("example.payment.api"));
        assertTrue(finding.fix().contains("without Boot repackage"));

        assertNoFindings(fixture("split").analyze(), 1, Status.DONE);
        assertNoFindings(fixture("empty").analyze(), 1, Status.NOT_APPLICABLE);
    }

    @Test
    void ac_adopt_06_rejects_a_repackaged_library_and_a_runner_without_repackage() throws IOException {
        var split = fixture("split");
        var library = split.projects().get(0);
        var runner = split.projects().get(1);
        assertEquals(Status.TODO, split.withProjects(repackage(library, true), runner).analyze().steps()
                .getFirst().status());
        var boot = project("legacy-payment", true, null, null, null, null);
        assertEquals(Status.TODO, split.withProjects(library, repackage(runner, false), boot).analyze().steps()
                .getFirst().status());
    }

    @Test
    void ac_adopt_07_requires_both_the_root_annotation_and_a_library_processor_version() throws IOException {
        var legacy = fixture("legacy");
        var missingBoth = onlyFinding(step(legacy.analyze(), 2, Status.TODO));
        assertEvidence(missingBoth, "package", "example.payment", "processor-option", "-Atopolith.apiVersion");
        assertTrue(missingBoth.fix().contains("@TopolithModule"));
        assertTrue(missingBoth.fix().contains("-Atopolith.apiVersion"));

        var versioned = project("legacy-payment", true, "example.payment.PaymentApplication",
                "1.0.0", null, legacy.library());
        var missingAnnotation = onlyFinding(step(legacy.withProjects(versioned).analyze(), 2, Status.TODO));
        assertTrue(missingAnnotation.fix().contains("@TopolithModule"));
        assertFalse(missingAnnotation.fix().contains("-Atopolith.apiVersion"));

        var split = fixture("split");
        assertNoFindings(split.analyze(), 2, Status.DONE);
        var unversioned = project("payment-module", false, null, null, null, split.library());
        var versionedRunner = project("payment-service", true, "example.runner.PaymentApplication",
                "1.0.0", null, split.runner());
        var missingVersion = onlyFinding(step(split.withProjects(unversioned, versionedRunner).analyze(),
                2, Status.TODO));
        assertTrue(missingVersion.fix().contains("-Atopolith.apiVersion"));
        assertFalse(missingVersion.fix().contains("@TopolithModule"));

        var empty = fixture("empty");
        onlyFinding(step(empty.analyze(), 2, Status.TODO));
    }

    @Test
    void ac_adopt_08_routes_owned_keys_and_reports_only_own_configured_application_files() throws IOException {
        var report = fixture("legacy").analyze();
        var findings = step(report, 3, Status.TODO).findings();
        assertEquals(9, findings.size());
        assertConfig(findings, "application.properties", "payment.currency", "config/modules/payment.yml");
        assertConfig(findings, "application.properties", "server.ssl.key-store", "config/payment-service/");
        assertConfig(findings, "application.properties", "spring.config.name", "config/payment-service/");
        assertConfig(findings, "config/application-http.properties", "server.port", "config/payment-service/");
        assertConfig(findings, "config/application-http.properties", "spring.config.name", "config/payment-service/");
        assertConfig(findings, "payments.yml", "payment.account.tags[0]", "config/modules/payment.yml");
        assertConfig(findings, "payments.yml", "logging.level.root", "config/payment-service/");
        assertConfig(findings, "config/local-dev.yaml", "payment.retries", "config/modules/payment.yml");
        assertConfig(findings, "qa.properties", "payment.region", "config/modules/payment.yml");
        assertFalse(ReportWriters.adoptionJson(report).contains("/opt/keys/local.p12"));

        assertNoFindings(fixture("split").analyze(), 3, Status.DONE);
        assertNoFindings(fixture("empty").analyze(), 3, Status.NOT_APPLICABLE);
    }

    @Test
    void ac_adopt_08_names_empty_or_unreadable_application_files() throws IOException {
        var fixture = fixture("empty");
        Files.writeString(fixture.library().resolve("application.yml"), "payment: [");
        Files.writeString(fixture.library().resolve("application-dev.properties"), "");
        var report = fixture.analyze();
        var findings = step(report, 3, Status.TODO).findings();
        assertEquals(2, findings.size());
        assertConfig(findings, "application.yml", "", "config/payment-service/");
        assertConfig(findings, "application-dev.properties", "", "config/payment-service/");
        assertEquals(List.of("application.yml"), report.inputs().unreadable());
    }

    @Test
    void ac_adopt_07_scopes_annotated_implementation_roots_to_the_library_output() throws IOException {
        var fixture = fixture("split");
        Path api = Files.createDirectories(temp.resolve("api-output"));
        writeType(api, "example/contracts/package-info", null, null, null, Opcodes.ACC_INTERFACE, writer -> {
            var module = writer.visitAnnotation("Lio/github/rey5137/topolith/annotation/TopolithModule;", false);
            module.visit("id", "payment");
            module.visitEnd();
        });
        writeType(api, "example/contracts/PaymentApi", null, null, null, Opcodes.ACC_INTERFACE, writer -> { });
        var projects = new ArrayList<>(fixture.projects);
        projects.add(new AdoptionPom.Project("payment-api", "jar", false, null, null,
                List.of(), Map.of(), List.of(), api));
        var report = AdoptionReport.analyze(List.of(fixture.library, fixture.runner, api),
                new AdoptionPom(projects, null, List.of()), "payment", AdoptionReport.Options.defaults());
        assertEquals(List.of(), report.diagnostics());
        assertNoFindings(report, 2, Status.DONE);

        var library = projects.getFirst();
        projects.set(0, new AdoptionPom.Project(library.artifactId(), library.packaging(), library.bootRepackage(),
                library.bootMainClass(), library.bootVersion(), library.compilerArguments(),
                library.resourceProperties(), library.dependencies()));
        report = AdoptionReport.analyze(List.of(fixture.library, fixture.runner, api),
                new AdoptionPom(projects, null, List.of()), "payment", AdoptionReport.Options.defaults());
        assertEquals(List.of(), report.diagnostics());
        assertNoFindings(report, 2, Status.DONE);
    }

    @Test
    void ac_adopt_08_ignores_dependency_configuration_without_a_project_output() throws IOException {
        var fixture = fixture("empty");
        writeType(fixture.library, ROOT + "package-info", null, null, null, Opcodes.ACC_INTERFACE, writer -> {
            var module = writer.visitAnnotation("Lio/github/rey5137/topolith/annotation/TopolithModule;", false);
            module.visit("id", "payment");
            module.visitEnd();
        });
        Path dependency = temp.resolve("other.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(dependency))) {
            jar.putNextEntry(new JarEntry("application.properties"));
            jar.write("payment.currency=USD".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        var project = new AdoptionPom.Project("payment", "jar", false, null, null,
                List.of(), Map.of(), List.of());
        var report = AdoptionReport.analyze(List.of(fixture.library, dependency),
                new AdoptionPom(List.of(project), null, List.of()), "payment", AdoptionReport.Options.defaults());
        assertNoFindings(report, 3, Status.NOT_APPLICABLE);
    }

    @Test
    void ac_adopt_09_resolves_composed_bean_defaults_and_aliased_attributes() throws IOException {
        var fixture = fixture("empty");
        String annotationName = ROOT + "PersistenceBean";
        writeType(fixture.library, annotationName, null, null, "java/lang/annotation/Annotation",
                Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, writer -> {
                    writer.visitAnnotation(BEAN, true).visitEnd();
                    beanAlias(writer, "candidate", "()Z", "defaultCandidate", false);
                    beanAlias(writer, "names", "()[Ljava/lang/String;", "name", new String[] { "paymentStore" });
                });
        writeType(fixture.library, ROOT + "Persistence", null, null, null, 0, writer -> {
            for (String name : List.of("qualified", "defaultStore")) {
                var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, name,
                        "()Ljavax/sql/DataSource;", null, null);
                var annotation = method.visitAnnotation("L" + annotationName + ";", true);
                if (name.equals("defaultStore")) annotation.visit("candidate", true);
                annotation.visitEnd();
                method.visitEnd();
            }
        });
        var findings = step(fixture.analyze(), 4, Status.TODO).findings();
        assertEquals(1, findings.size());
        assertPersistence(findings, "paymentStore", "javax.sql.DataSource", "example.payment.Persistence");
    }

    private static void beanAlias(ClassWriter writer, String name, String descriptor, String target, Object value) {
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, name, descriptor, null, null);
        var alias = method.visitAnnotation("Lorg/springframework/core/annotation/AliasFor;", true);
        alias.visit("annotation", org.objectweb.asm.Type.getType(BEAN));
        alias.visit("attribute", target);
        alias.visitEnd();
        var defaultValue = method.visitAnnotationDefault();
        if (value instanceof String[] names) {
            var array = defaultValue.visitArray(null);
            for (String entry : names) array.visit(null, entry);
            array.visitEnd();
        } else {
            defaultValue.visit(null, value);
        }
        defaultValue.visitEnd();
        method.visitEnd();
    }

    @Test
    void ac_adopt_09_flags_all_default_candidates_and_outside_persistence_types() throws IOException {
        var legacy = fixture("legacy");
        var findings = step(legacy.analyze(), 4, Status.TODO).findings();
        assertEquals(7, findings.size(), findings::toString);
        String owner = "example.payment.Persistence";
        assertPersistence(findings, "legacyDataSource", "javax.sql.DataSource", owner);
        assertPersistence(findings, "entityManager", "jakarta.persistence.EntityManagerFactory", owner);
        assertPersistence(findings, "transactionManager", "example.payment.LocalTransactionManager", owner);
        assertPersistence(findings, "flyway", "org.flywaydb.core.Flyway", owner);
        assertPersistence(findings, "liquibase", "liquibase.integration.spring.SpringLiquibase", owner);
        assertPersistence(findings, "", "entity", "example.store.PaymentEntity");
        assertPersistence(findings, "", "repository", "example.store.PaymentRepository");
        assertTrue(findings.stream().filter(finding -> finding.kind().equals("persistence-bean"))
                .allMatch(finding -> finding.fix().contains("@Bean(defaultCandidate = false)")));

        assertNoFindings(fixture("split").analyze(), 4, Status.DONE);
        assertNoFindings(fixture("empty").analyze(), 4, Status.NOT_APPLICABLE);
    }

    @Test
    void ac_adopt_25_recommends_renaming_only_the_clashing_persistence_bean() throws IOException {
        var findings = step(fixture("legacy").analyze(), 4, Status.TODO).findings();
        var clashing = findings.stream().filter(finding -> "transactionManager".equals(finding.evidence().get("bean")))
                .findFirst().orElseThrow();
        assertEquals("Set @Bean(defaultCandidate = false), rename the bean to 'paymentTransactionManager', "
                + "and inject it by that qualifier.", clashing.fix());
        var distinct = findings.stream().filter(finding -> "legacyDataSource".equals(finding.evidence().get("bean")))
                .findFirst().orElseThrow();
        assertEquals("Set @Bean(defaultCandidate = false) and inject the bean by qualifier.", distinct.fix());
    }

    private Fixture fixture(String name) throws IOException {
        Path source = Path.of("src/test/resources/adopt-" + name);
        Path assembly = temp.resolve(name);
        Path library = Files.createDirectories(assembly.resolve("library"));
        Path runner = assembly.resolve("runner");
        var properties = new Properties();
        try (var in = Files.newInputStream(source.resolve("effective.properties"))) {
            properties.load(in);
        }
        for (String part : List.of("library", "runner")) {
            Path resources = source.resolve(part);
            if (!Files.isDirectory(resources)) continue;
            try (var paths = Files.walk(resources)) {
                for (Path resource : paths.filter(Files::isRegularFile).toList()) {
                    Path target = assembly.resolve(part).resolve(resources.relativize(resource));
                    Files.createDirectories(target.getParent());
                    Files.copy(resource, target);
                }
            }
        }
        writeType(library, ROOT + "api/PaymentService", null, null, null, Opcodes.ACC_INTERFACE, node -> { });
        var projects = new ArrayList<AdoptionPom.Project>();
        projects.add(project(properties, "library", library));
        if (name.equals("split")) {
            projects.add(project(properties, "runner", runner));
            split(library, runner);
        } else {
            main(library, ROOT + "PaymentApplication");
            if (name.equals("legacy")) persistence(library, ROOT, "example/store/", false);
        }
        return new Fixture(library, runner, projects);
    }

    private static void split(Path library, Path runner) throws IOException {
        writeType(library, ROOT + "package-info", null, null, null, Opcodes.ACC_INTERFACE, writer -> {
            var module = writer.visitAnnotation("Lio/github/rey5137/topolith/annotation/TopolithModule;", false);
            module.visit("id", "payment");
            module.visitEnd();
        });
        writeType(library, ROOT + "PaymentModule", null, null, null, 0, writer -> { });
        main(runner, "example/runner/PaymentApplication");
        persistence(library, ROOT, ROOT + "store/", true);
        persistence(runner, "example/runner/", "example/runner/store/", false);
    }

    private static void persistence(Path output, String owner, String store, boolean adopted) throws IOException {
        writeType(output, owner + "Persistence", null, null, null, 0, writer -> {
            bean(writer, "dataSource", "javax/sql/DataSource", adopted ? false : null, "legacyDataSource");
            bean(writer, "entityManager", "jakarta/persistence/EntityManagerFactory", !adopted, null);
            bean(writer, "transactionManager", owner + "LocalTransactionManager", !adopted, null);
            bean(writer, "flyway", "org/flywaydb/core/Flyway", !adopted, null);
            bean(writer, "liquibase", "liquibase/integration/spring/SpringLiquibase", !adopted, null);
            bean(writer, "message", "java/lang/String", null, null);
        });
        writeType(output, owner + "LocalTransactionManager", "org/springframework/orm/jpa/JpaTransactionManager",
                null, null, 0, writer -> { });
        writeType(output, store + "PaymentEntity", null, null, "Ljakarta/persistence/Entity;", 0, writer -> { });
        writeType(output, store + "PaymentRepository", null, store + "CommonRepository", null,
                Opcodes.ACC_INTERFACE, writer -> { });
        writeType(output, store + "CommonRepository", null, DATA + "CrudRepository",
                "L" + DATA + "NoRepositoryBean;", Opcodes.ACC_INTERFACE, writer -> { });
    }

    private static void bean(ClassWriter writer, String member, String type, Boolean candidate, String alias) {
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC, member, "()L" + type + ";", null, null);
        var annotation = method.visitAnnotation(BEAN, true);
        if (candidate != null) annotation.visit("defaultCandidate", candidate);
        if (alias != null) {
            var names = annotation.visitArray("name");
            names.visit(null, alias);
            names.visitEnd();
        }
        annotation.visitEnd();
        method.visitCode();
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
    }

    private static void main(Path output, String name) throws IOException {
        writeType(output, name, null, null, null, 0, writer -> {
            var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                    "main", "([Ljava/lang/String;)V", null, null);
            method.visitCode();
            method.visitInsn(Opcodes.RETURN);
            method.visitMaxs(0, 1);
            method.visitEnd();
        });
    }

    private static void writeType(Path output, String name, String parent, String parentInterface, String annotation,
                                  int access, Consumer<ClassWriter> body) throws IOException {
        var writer = new ClassWriter(0);
        if ((access & Opcodes.ACC_INTERFACE) != 0) access |= Opcodes.ACC_ABSTRACT;
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | access, name, null,
                parent == null ? "java/lang/Object" : parent,
                parentInterface == null ? null : new String[] { parentInterface });
        if (annotation != null) writer.visitAnnotation(annotation, true).visitEnd();
        body.accept(writer);
        writer.visitEnd();
        Path file = output.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    private static AdoptionPom.Project project(Properties properties, String prefix, Path output) {
        return project(properties.getProperty(prefix + ".artifact"),
                Boolean.parseBoolean(properties.getProperty(prefix + ".repackage")),
                properties.getProperty(prefix + ".main"), properties.getProperty(prefix + ".apiVersion"),
                properties.getProperty(prefix + ".spring.config.name"), output);
    }

    private static AdoptionPom.Project project(String artifact, boolean repackage, String main, String version,
                                               String configName, Path output) {
        return new AdoptionPom.Project(artifact, "jar", repackage, main, "4.0.0",
                version == null ? List.of() : List.of("-Atopolith.apiVersion=" + version),
                configName == null ? Map.of() : Map.of("spring.config.name", configName), List.of(), output);
    }

    private static AdoptionPom.Project repackage(AdoptionPom.Project project, boolean value) {
        return new AdoptionPom.Project(project.artifactId(), project.packaging(), value, project.bootMainClass(),
                project.bootVersion(), project.compilerArguments(), project.resourceProperties(),
                project.dependencies(), project.output());
    }

    private static Step step(AdoptionReport report, int number, Status status) {
        assertTrue(report.diagnostics().isEmpty(), () -> report.diagnostics().toString());
        var step = report.steps().get(number - 1);
        assertEquals(number, step.step());
        assertEquals(status, step.status());
        return step;
    }

    private static Finding onlyFinding(Step step) {
        assertEquals(1, step.findings().size());
        return step.findings().getFirst();
    }

    private static void assertNoFindings(AdoptionReport report, int number, Status status) {
        assertTrue(step(report, number, status).findings().isEmpty());
    }

    private static void assertConfig(List<Finding> findings, String file, String key, String target) {
        assertHasEvidence(findings, "file", file, "key", key, "target", target);
    }

    private static void assertPersistence(List<Finding> findings, String bean, String type, String owner) {
        assertHasEvidence(findings, "bean", bean, "type", type, "class", owner);
    }

    private static void assertHasEvidence(List<Finding> findings, String... pairs) {
        var expected = List.of(pairs);
        assertTrue(findings.stream().anyMatch(finding -> flattenedEvidence(finding).equals(expected)),
                () -> "Missing evidence: " + expected + " in " + findings);
    }

    private static void assertEvidence(Finding finding, String... pairs) {
        assertEquals(List.of(pairs), flattenedEvidence(finding));
    }

    private static List<String> flattenedEvidence(Finding finding) {
        var evidence = new ArrayList<String>();
        finding.evidence().forEach((key, value) -> {
            evidence.add(key);
            evidence.add(value);
        });
        return evidence;
    }

    private record Fixture(Path library, Path runner, List<AdoptionPom.Project> projects) {
        Fixture withProjects(AdoptionPom.Project... projects) {
            return new Fixture(library, runner, List.of(projects));
        }

        AdoptionReport analyze() throws IOException {
            List<Path> entries = Files.isDirectory(runner) ? List.of(library, runner) : List.of(library);
            return AdoptionReport.analyze(entries, new AdoptionPom(projects, "4.0.0", List.of()), "payment",
                    AdoptionReport.Options.defaults());
        }
    }
}
