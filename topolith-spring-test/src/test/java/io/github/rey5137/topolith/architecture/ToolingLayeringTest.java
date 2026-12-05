package io.github.rey5137.topolith.architecture;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.*;

class ToolingLayeringTest {
    private static final String BASE = "io.github.rey5137.topolith";
    private static final List<String> RUNTIME = List.of("core", "spring-boot", "events", "spring-cloud",
            "spring-cloud-gateway", "processor", "spring-test");
    private static final ArchRule NO_RUNTIME_TOOLING = noClasses().that().resideInAnyPackage(
            BASE + ".core..", BASE + ".annotation..", BASE + ".contract..", BASE + ".spring..",
            BASE + ".events..", BASE + ".processor..")
            .should().dependOnClassesThat().resideInAPackage(BASE + ".tooling..");
    // D-220: tooling.internal is shared only between the tooling and Maven plugin artifacts.
    private static final ArchRule TOOLING_INTERNAL_ONLY_FROM_TOOLING_AND_PLUGIN = noClasses().that()
            .resideOutsideOfPackages(BASE + ".tooling..", BASE + ".maven..")
            .should().dependOnClassesThat().resideInAPackage(BASE + ".tooling.internal..");

    @TempDir Path temp;

    private Path root() {
        Path root = Path.of("..").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(root.resolve("topolith-tooling/pom.xml")));
        return root;
    }

    @Test
    void ac_build_29_reactor_bom_and_tooling_dependencies() throws Exception {
        assertEquals("1", xpath(pom(root().resolve("pom.xml")),
                "count(/project/modules/module[text()='topolith-tooling'])"));
        assertEquals("1", xpath(pom(root().resolve("topolith-bom/pom.xml")),
                "count(/project/dependencyManagement/dependencies/dependency[artifactId='topolith-tooling'])"));
        Document tooling = pom(root().resolve("topolith-tooling/pom.xml"));
        assertEquals("topolith-tooling", xpath(tooling, "/project/artifactId"));
        assertToolingDependencies(tooling);
        for (String forbidden : List.of("org.springframework:spring-core", "org.apache.maven:maven-plugin-api",
                "com.fasterxml.jackson.core:jackson-databind", "example:unexpected")) {
            assertThrows(AssertionError.class, () -> assertToolingDependencies(dependencyPom(forbidden, "")));
        }
    }

    private static void assertToolingDependencies(Document pom) {
        Set<String> allowed = Set.of("io.github.rey5137:topolith-core", "org.ow2.asm:asm", "org.ow2.asm:asm-tree",
                "org.ow2.asm:asm-commons", "org.yaml:snakeyaml");
        var dependencies = pom.getElementsByTagName("dependency");
        assertTrue(dependencies.getLength() > 0, "tooling dependencies must be checked");
        for (int i = 0; i < dependencies.getLength(); i++) {
            Element dependency = (Element) dependencies.item(i);
            if (child(dependency, "scope").equals("test")) continue;
            String id = child(dependency, "groupId") + ":" + child(dependency, "artifactId");
            assertTrue(allowed.contains(id), "Forbidden tooling dependency: " + id);
        }
    }

    @Test
    void ac_build_30_runtime_bytecode_never_depends_on_tooling() throws Exception {
        var importer = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests());
        // Gateway depends on spring-test for tests; GatewayToolingLayeringTest checks its bytecode there.
        for (String module : RUNTIME.stream().filter(m -> !m.equals("spring-cloud-gateway")).toList()) {
            Path classes = root().resolve("topolith-" + module + "/target/classes");
            assertTrue(Files.isDirectory(classes), "Missing compiled runtime module: " + module);
            var types = importer.importPath(classes);
            assertFalse(types.isEmpty(), "Empty runtime module: " + module);
            NO_RUNTIME_TOOLING.check(types);
        }
    }

    @Test
    void ac_build_30_archunit_rejects_each_runtime_package_and_allows_plugin_and_tests() throws Exception {
        for (String pkg : List.of("core", "annotation", "contract", "spring.boot", "events", "spring.cloud",
                "spring.cloud.gateway", "processor", "spring.test")) {
            Path fixture = fixture(pkg, "BadRuntime");
            var result = NO_RUNTIME_TOOLING.evaluate(new ClassFileImporter().importPath(fixture));
            assertTrue(result.hasViolation(), "Rule failed to reject " + pkg);
            assertTrue(result.getFailureReport().toString().contains("tooling.ExtractionReport"));
        }
        NO_RUNTIME_TOOLING.allowEmptyShould(true).check(
                new ClassFileImporter().importPath(fixture("maven", "AllowedPlugin")));
        Path test = temp.resolve("target/test-classes");
        Files.createDirectories(test);
        Path fixture = fixture("spring.test", "AllowedTest");
        Files.copy(fixture, test.resolve("AllowedTest.class"));
        var imported = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPath(test);
        assertTrue(imported.isEmpty(), "Runtime scan must exclude test bytecode");
    }

    @Test
    void tooling_internal_is_used_only_from_tooling_and_maven_plugin() throws Exception {
        var importer = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests());
        for (String module : List.of("core", "spring-boot", "events", "spring-cloud", "processor", "spring-test",
                "tooling")) {
            Path classes = root().resolve("topolith-" + module + "/target/classes");
            assertTrue(Files.isDirectory(classes), "Missing compiled module: " + module);
            TOOLING_INTERNAL_ONLY_FROM_TOOLING_AND_PLUGIN.allowEmptyShould(true).check(importer.importPath(classes));
        }
        for (String pkg : List.of("core", "spring.boot", "spring.test", "toolingx", "example")) {
            Path fixture = fixture(pkg, "BadInternalUse", "tooling/internal/BytecodeIndex");
            var result = TOOLING_INTERNAL_ONLY_FROM_TOOLING_AND_PLUGIN.evaluate(
                    new ClassFileImporter().importPath(fixture));
            assertTrue(result.hasViolation(), "Rule failed to reject " + pkg);
            assertTrue(result.getFailureReport().toString().contains("tooling.internal.BytecodeIndex"));
        }
        for (String pkg : List.of("maven", "tooling", "tooling.internal")) {
            TOOLING_INTERNAL_ONLY_FROM_TOOLING_AND_PLUGIN.allowEmptyShould(true).check(new ClassFileImporter()
                    .importPath(fixture(pkg, "AllowedInternalUse", "tooling/internal/BytecodeIndex")));
        }
    }

    private Path fixture(String pkg, String name) throws Exception {
        return fixture(pkg, name, "tooling/ExtractionReport");
    }

    private Path fixture(String pkg, String name, String toolingType) throws Exception {
        ClassWriter writer = new ClassWriter(0);
        String internal = (BASE + "." + pkg + "." + name).replace('.', '/');
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internal, null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PRIVATE, "report", "L" + BASE.replace('.', '/')
                + "/" + toolingType + ";", null, null).visitEnd();
        writer.visitEnd();
        Path path = temp.resolve(name + pkg + ".class");
        Files.write(path, writer.toByteArray());
        return path;
    }

    @Test
    void ac_build_30_runtime_poms_reject_tooling_except_in_test_scope() throws Exception {
        for (String module : RUNTIME) {
            assertNoRuntimeTooling(pom(root().resolve("topolith-" + module + "/pom.xml")));
        }
        for (String scope : List.of("", "compile", "runtime", "provided", "system")) {
            assertThrows(AssertionError.class, () -> assertNoRuntimeTooling(
                    dependencyPom("io.github.rey5137:topolith-tooling", scope)));
        }
        assertNoRuntimeTooling(dependencyPom("io.github.rey5137:topolith-tooling", "test"));
    }

    private static void assertNoRuntimeTooling(Document pom) throws Exception {
        assertEquals("0", xpath(pom, "count(//dependency[groupId='io.github.rey5137' "
                + "and artifactId='topolith-tooling' and not(scope='test')])"));
    }

    private static String child(Element element, String name) {
        var children = element.getElementsByTagName(name);
        return children.getLength() == 0 ? "" : children.item(0).getTextContent().strip();
    }

    private static Document dependencyPom(String id, String scope) throws Exception {
        String[] parts = id.split(":");
        String xml = "<project><dependencies><dependency><groupId>" + parts[0] + "</groupId><artifactId>" + parts[1]
                + "</artifactId><scope>" + scope + "</scope></dependency></dependencies></project>";
        return parse(xml.getBytes(StandardCharsets.UTF_8));
    }

    private static Document pom(Path path) throws Exception {
        return parse(Files.readAllBytes(path));
    }

    private static Document parse(byte[] bytes) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private static String xpath(Document document, String expression) throws Exception {
        return XPathFactory.newInstance().newXPath().evaluate(expression, document);
    }
}
