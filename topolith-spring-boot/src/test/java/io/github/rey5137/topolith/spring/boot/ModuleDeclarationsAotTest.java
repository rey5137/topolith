package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.asm.ClassWriter;
import org.springframework.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleDeclarationsAotTest {
    private static final String PACKAGE = "com.example.sample";
    private static final String CONTRACT = PACKAGE + ".api.Contract";
    private static final String SECOND = PACKAGE + ".api.SecondContract";

    @TempDir
    Path temp;

    @Test
    void ac_aot_07_matching_empty_declaration_is_a_generated_empty_set() throws IOException {
        declaration(temp, PACKAGE, "sample", Set.of());
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(temp)) {
            assertEquals(Set.of(), ModuleDeclarations.listedForAot(loader, module()));
        }
    }

    @Test
    void ac_aot_07_listed_set_is_the_union_of_matching_declarations_intersected_with_provides() throws IOException {
        Path first = Fixtures.dir(temp, "first");
        Path second = Fixtures.dir(temp, "second");
        Path third = Fixtures.dir(temp, "third");
        declaration(first, PACKAGE, "sample", Set.of(CONTRACT, PACKAGE + ".api.Omitted"));
        declaration(second, PACKAGE, "other", Set.of(PACKAGE + ".api.Other"));
        declaration(third, PACKAGE, "sample", Set.of(SECOND));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(first, second, third)) {
            assertEquals(Set.of(CONTRACT, SECOND), ModuleDeclarations.listedForAot(loader, module()));
        }
    }

    @Test
    void ac_aot_08_missing_unannotated_and_wrong_id_declarations_fail_with_tl0064() throws IOException {
        for (String kind : List.of("missing", "unannotated", "wrong-id")) {
            Path root = Fixtures.dir(temp, kind);
            if (!kind.equals("missing")) {
                declaration(root, PACKAGE, kind.equals("unannotated") ? null : "other", Set.of(CONTRACT));
            }
            try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
                assertEquals(Set.of(), ModuleDeclarations.listed(loader, module()));
                TopolithException failure = assertThrows(TopolithException.class,
                        () -> ModuleDeclarations.listedForAot(loader, module()));
                assertEquals(List.of(TopolithCode.TL0064), failure.diagnostics().stream().map(d -> d.code()).toList());
                assertTrue(failure.getMessage().contains("module 'sample'"), failure.getMessage());
            }
        }
    }

    private static ModuleDescriptor module() {
        return ModuleDescriptor.builder("sample").packageName(PACKAGE).apiPackages(List.of(PACKAGE + ".api"))
                .apiVersion("1.0.0").provides(Set.of(CONTRACT, SECOND)).build();
    }

    static void declaration(Path root, String packageName, String id, Set<String> provides) throws IOException {
        String name = packageName.replace('.', '/') + "/package-info";
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE | Opcodes.ACC_SYNTHETIC,
                name, null, "java/lang/Object", null);
        if (id != null) {
            var annotation = writer.visitAnnotation("Lio/github/rey5137/topolith/annotation/TopolithModule;", false);
            annotation.visit("id", id);
            var listed = annotation.visitArray("provides");
            provides.forEach(contract -> listed.visit(null, contract));
            listed.visitEnd();
            annotation.visitEnd();
        }
        writer.visitEnd();
        Path target = root.resolve(name + ".class");
        Files.createDirectories(target.getParent());
        Files.write(target, writer.toByteArray());
    }
}
