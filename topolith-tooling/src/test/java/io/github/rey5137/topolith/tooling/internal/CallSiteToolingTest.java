package io.github.rey5137.topolith.tooling.internal;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import java.nio.file.Files;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static org.junit.jupiter.api.Assertions.*;

class CallSiteToolingTest {
    private CallSiteIndex.ClassSites fixture() throws Exception {
        ClassPathModel model = ClassPathModel.read(List.of(Path.of("target/test-classes")));
        return new CallSiteIndex(model).classes().stream()
                .filter(type -> type.name().equals(LoopCallSiteFixture.class.getName().replace('.', '/')))
                .findFirst().orElseThrow();
    }

    @Test
    void ac_rep_01_indexes_every_instruction_without_collapsing_calls() throws Exception {
        var sites = fixture();
        ClassNode type = new ClassNode();
        new ClassReader(LoopCallSiteFixture.class.getName()).accept(type, 0);
        int calls = 0;
        int dynamic = 0;
        for (var method : type.methods) {
            for (int i = 0; i < method.instructions.size(); i++) {
                var instruction = method.instructions.get(i);
                int index = i;
                if (instruction instanceof MethodInsnNode call) {
                    calls++;
                    var site = sites.calls().stream().filter(s -> s.bytecodeOrigin().name().equals(method.name)
                            && s.bytecodeOrigin().descriptor().equals(method.desc) && s.instructionIndex() == index)
                            .findFirst().orElseThrow();
                    assertEquals(new CallSiteIndex.Method(call.owner, call.name, call.desc), site.target());
                } else if (instruction instanceof InvokeDynamicInsnNode call) {
                    dynamic++;
                    var site = sites.dynamic().stream().filter(s -> s.bytecodeOrigin().name().equals(method.name)
                            && s.instructionIndex() == index).findFirst().orElseThrow();
                    assertEquals(call.name, site.name());
                    assertEquals(call.desc, site.descriptor());
                    assertEquals(call.bsm.getOwner(), site.bootstrap().owner());
                }
            }
        }
        assertEquals(calls, sites.calls().size());
        assertEquals(dynamic, sites.dynamic().size());
        assertEquals(3, dynamic);
    }

    @Test
    void ac_rep_01_backward_branches_and_d219_transitive_lambda_origins() throws Exception {
        var sites = fixture();
        Set<String> loops = sites.calls().stream().filter(CallSiteIndex.CallSite::insideBackwardBranch)
                .map(s -> s.target().name()).collect(Collectors.toSet());
        assertEquals(Set.of("inFor", "loopCondition", "inWhile", "inDoWhile", "inArray", "hasNext", "next",
                "inIterable", "inNested", "controlled", "run"), loops);
        for (String name : List.of("inLambda", "inNestedLambda")) {
            var site = sites.calls().stream().filter(s -> s.target().name().equals(name)).findFirst().orElseThrow();
            assertEquals("examples", site.origin().name());
            assertTrue(site.bytecodeOrigin().name().startsWith("lambda$"));
            assertFalse(site.insideBackwardBranch());
            assertTrue(site.inLoop());
        }
        assertEquals(1, sites.dynamic().stream().filter(CallSiteIndex.DynamicSite::insideBackwardBranch).count());
        assertEquals(2, sites.dynamic().stream().filter(CallSiteIndex.DynamicSite::inLoop).count());
        var reference = sites.dynamic().stream().filter(s -> s.implementation().name().equals("staticCall"))
                .findFirst().orElseThrow();
        assertEquals("examples", reference.origin().name());
        assertFalse(reference.inLoop());
        // The explicit static invocation is one MethodInsnNode; the reference adds only one dynamic site.
        assertEquals(1, sites.calls().stream().filter(s -> s.target().name().equals("staticCall")).count());
    }

    @Test
    void ac_rep_01_serializable_lambdas_keep_source_origins_and_method_references_stay_dynamic() throws Exception {
        var model = ClassPathModel.read(List.of(Path.of("target/test-classes")));
        var sites = new CallSiteIndex(model).classes().stream().filter(type -> type.name().equals(
                CallSiteOriginsToolingFixture.class.getName().replace('.', '/'))).findFirst().orElseThrow();
        assertEquals(4, sites.dynamic().size());
        assertTrue(sites.calls().stream()
                .noneMatch(site -> site.bytecodeOrigin().name().equals("$deserializeLambda$")));
        assertTrue(sites.dynamic().stream()
                .noneMatch(site -> site.bytecodeOrigin().name().equals("$deserializeLambda$")));
        for (String name : List.of("target", "nestedTarget")) {
            var call = sites.calls().stream().filter(site -> site.target().name().equals(name))
                    .findFirst().orElseThrow();
            assertEquals("enclosing", call.origin().name());
            assertTrue(call.inLoop());
            assertFalse(call.insideBackwardBranch());
        }
        var reference = sites.dynamic().stream().filter(site -> site.implementation() != null
                && site.implementation().name().equals("target")).findFirst().orElseThrow();
        assertEquals("enclosing", reference.origin().name());
        assertTrue(reference.insideBackwardBranch());
        assertEquals(1, sites.calls().stream().filter(site -> site.target().name().equals("target")).count());
        assertTrue(sites.dynamic().stream().anyMatch(site -> site.bootstrap().name().equals("altMetafactory")));
        var concat = sites.dynamic().stream().filter(site -> site.bootstrap().owner()
                .equals("java/lang/invoke/StringConcatFactory")).findFirst().orElseThrow();
        assertNull(concat.implementation());
        assertEquals("enclosing", concat.origin().name());
        assertFalse(concat.inLoop());
    }

    @Test
    void ac_rep_01_records_non_lambda_dynamic_and_switch_backward_edges(@TempDir Path output) throws Exception {
        var type = new org.objectweb.asm.ClassWriter(0);
        type.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/Calls", null, "java/lang/Object", null);
        for (boolean table : List.of(true, false)) {
            var method = type.visitMethod(Opcodes.ACC_STATIC, table ? "table" : "lookup", "()V", null, null);
            var target = new org.objectweb.asm.Label();
            method.visitCode();
            method.visitLabel(target);
            method.visitInvokeDynamicInsn("makeConcatWithConstants", "()Ljava/lang/String;",
                    new org.objectweb.asm.Handle(Opcodes.H_INVOKESTATIC,
                            "java/lang/invoke/StringConcatFactory", "makeConcatWithConstants",
                            "()Ljava/lang/invoke/CallSite;", false), "text");
            method.visitInsn(Opcodes.POP);
            method.visitInsn(Opcodes.ICONST_0);
            if (table) method.visitTableSwitchInsn(0, 0, target, target);
            else method.visitLookupSwitchInsn(target, new int[]{0}, new org.objectweb.asm.Label[]{target});
            method.visitMaxs(1, 0);
            method.visitEnd();
        }
        type.visitEnd();
        Files.createDirectories(output.resolve("example"));
        Files.write(output.resolve("example/Calls.class"), type.toByteArray());
        var model = ClassPathModel.read(List.of(output));
        var sites = new CallSiteIndex(model).classes().getFirst();
        assertEquals(2, sites.dynamic().size());
        assertTrue(sites.dynamic().stream().allMatch(CallSiteIndex.DynamicSite::insideBackwardBranch));
        assertTrue(sites.dynamic().stream().allMatch(s -> s.implementation() == null));
    }
}
