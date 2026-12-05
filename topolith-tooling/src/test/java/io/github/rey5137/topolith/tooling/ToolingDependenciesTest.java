package io.github.rey5137.topolith.tooling;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.junit.jupiter.api.Assertions.*;

class ToolingDependenciesTest {
    private static final ArchRule BUILD_TIME_ONLY = classes().should().onlyDependOnClassesThat()
            .resideInAnyPackage("java..", "jdk..", "javax.xml.stream..", "io.github.rey5137.topolith.tooling..",
                    "io.github.rey5137.topolith.core..", "io.github.rey5137.topolith.annotation..",
                    "io.github.rey5137.topolith.contract..", "org.objectweb.asm..", "org.yaml.snakeyaml..");

    @Test
    void ac_build_29_tooling_uses_only_jdk_core_asm_and_permitted_yaml() {
        var types = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("io.github.rey5137.topolith.tooling");
        assertFalse(types.isEmpty(), "Tooling bytecode must be checked");
        BUILD_TIME_ONLY.check(types);
    }

    @Test
    void ac_build_29_boundary_accepts_the_jdk_streaming_xml_api(@TempDir Path temp) throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/XmlTooling", null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PRIVATE, "xml", "Ljavax/xml/stream/XMLInputFactory;", null, null).visitEnd();
        writer.visitEnd();
        Path path = temp.resolve("XmlTooling.class");
        Files.write(path, writer.toByteArray());
        var result = BUILD_TIME_ONLY.evaluate(new ClassFileImporter().importPath(path));
        assertFalse(result.hasViolation(), result.getFailureReport().toString());
    }

    @Test
    void ac_build_29_boundary_rejects_spring_maven_and_json_dependencies(@TempDir Path temp) throws Exception {
        for (String forbidden : List.of("org/springframework/context/ApplicationContext",
                "org/apache/maven/plugin/AbstractMojo", "com/fasterxml/jackson/databind/ObjectMapper")) {
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/BadTooling", null, "java/lang/Object", null);
            writer.visitField(Opcodes.ACC_PRIVATE, "forbidden", "L" + forbidden + ";", null, null).visitEnd();
            writer.visitEnd();
            Path path = temp.resolve("BadTooling.class");
            Files.write(path, writer.toByteArray());
            var result = BUILD_TIME_ONLY.evaluate(new ClassFileImporter().importPath(path));
            assertTrue(result.hasViolation(), "Rule accepted " + forbidden);
            assertTrue(result.getFailureReport().toString().contains(forbidden.replace('/', '.')));
        }
    }
}
