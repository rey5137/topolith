package io.github.rey5137.topolith.tooling.internal;

import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.github.rey5137.topolith.core.TopolithCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopCallSiteSpikeTest {
    private record Site(String origin, String owner, String name, String descriptor, int line)
            implements Comparable<Site> {
        @Override
        public int compareTo(Site other) {
            return toString().compareTo(other.toString());
        }
    }

    private record AsmSite(Site site, String bytecodeOrigin, boolean inLoop) { }

    private record Scan(Set<Site> calls, Set<Site> loops, List<AsmSite> originalCalls,
                        List<AsmSite> dynamic) { }

    @Test
    void loop_shapes_and_fixture_parity() throws Exception {
        Path fixture = Path.of("target/test-classes", LoopCallSiteFixture.class.getName().replace('.', '/') + ".class");
        Scan scan = scan(List.of(fixture));
        Set<String> loopSites = scan.loops().stream().map(LoopCallSiteSpikeTest::nameAndLine)
                .collect(Collectors.toSet());
        assertEquals(Set.of("inFor@22", "loopCondition@24", "inWhile@25", "inDoWhile@28", "inArray@31",
                "hasNext@33", "next@33", "inIterable@34", "inNested@38", "controlled@43", "run@52"), loopSites);
        assertEquals(loopSites.size(), scan.loops().size());
        Set<Site> outsideSites = new TreeSet<>(scan.calls());
        outsideSites.removeAll(scan.loops());
        Set<String> outside = outsideSites.stream().map(LoopCallSiteSpikeTest::nameAndLine)
                .collect(Collectors.toSet());
        assertEquals(Set.of("<init>@3", "straight@5", "conditional@7", "risky@10", "caught@12", "switched@15",
                "other@16", "<init>@18", "staticCall@19", "iterator@33", "inLambda@48", "inNestedLambda@49",
                "run@50", "run@54"), outside);
        assertEquals(outside.size(), outsideSites.size());
        assertEquals(3, scan.dynamic().size());
        assertEquals(1, scan.dynamic().stream().filter(AsmSite::inLoop).count());
        assertEquals("run", scan.dynamic().stream().filter(AsmSite::inLoop).findFirst().orElseThrow().site().name());
        for (String name : List.of("inLambda", "inNestedLambda")) {
            AsmSite call = scan.originalCalls().stream().filter(site -> site.site().name().equals(name))
                    .findFirst().orElseThrow();
            assertTrue(call.bytecodeOrigin().contains(".lambda$"));
            assertTrue(call.site().origin().contains(".examples("));
            assertFalse(call.inLoop());
        }
        compare("fixture", scan, new ClassFileImporter().importPath(fixture));
    }

    @Test
    void compiled_main_corpus_parity() throws Exception {
        Path core = Path.of(TopolithCode.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path tooling = Path.of(BytecodeIndex.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        compareCorpusRoot(core);
        compareCorpusRoot(tooling);
    }

    @Test
    void corpus_accepts_a_classpath_jar(@TempDir Path temp) throws Exception {
        Path fixture = Path.of("target/test-classes", LoopCallSiteFixture.class.getName().replace('.', '/') + ".class");
        Path jar = temp.resolve("fixture.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry(LoopCallSiteFixture.class.getName().replace('.', '/') + ".class"));
            Files.copy(fixture, output);
            output.closeEntry();
        }
        compareCorpusRoot(jar);
    }

    private static void compareCorpusRoot(Path root) throws Exception {
        ClassFileImporter importer = new ClassFileImporter();
        if (Files.isDirectory(root)) {
            List<Path> files = classFiles(root);
            System.out.println("SPIKE corpus " + root + " classes=" + files.size());
            compare(root.toString(), scan(files), importer.importPath(root));
        } else {
            try (FileSystem archive = FileSystems.newFileSystem(root); JarFile jar = new JarFile(root.toFile())) {
                List<Path> files = classFiles(archive.getPath("/"));
                System.out.println("SPIKE corpus " + root + " classes=" + files.size());
                compare(root.toString(), scan(files), importer.importJar(jar));
            }
        }
    }

    private static List<Path> classFiles(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> files = paths.filter(path -> path.toString().endsWith(".class")).sorted().toList();
            assertFalse(files.isEmpty(), "no classes in corpus root " + root);
            return files;
        }
    }

    private static Scan scan(List<Path> files) throws IOException {
        Set<Site> calls = new TreeSet<>();
        Set<Site> loops = new TreeSet<>();
        List<AsmSite> originalCalls = new ArrayList<>();
        List<AsmSite> dynamic = new ArrayList<>();
        for (Path file : files) {
            ClassNode type = new ClassNode();
            new ClassReader(Files.readAllBytes(file)).accept(type, 0);
            Map<String, String> lambdaOrigins = lambdaOrigins(type);
            for (MethodNode method : type.methods) {
                AbstractInsnNode[] insns = method.instructions.toArray();
                boolean[] inLoop = new boolean[insns.length];
                for (int i = 0; i < insns.length; i++) {
                    List<LabelNode> targets = targets(insns[i]);
                    for (LabelNode target : targets) {
                        int start = method.instructions.indexOf(target);
                        if (start <= i) {
                            for (int j = start; j <= i; j++) inLoop[j] = true;
                        }
                    }
                }
                int line = 0;
                String bytecodeOrigin = type.name + "." + method.name + method.desc;
                String origin = enclosingOrigin(bytecodeOrigin, lambdaOrigins);
                for (int i = 0; i < insns.length; i++) {
                    if (insns[i] instanceof LineNumberNode number) line = number.line;
                    if (insns[i] instanceof MethodInsnNode call) {
                        Site site = new Site(origin, call.owner, call.name, call.desc, line);
                        calls.add(site);
                        originalCalls.add(new AsmSite(site, bytecodeOrigin, inLoop[i]));
                        if (inLoop[i]) loops.add(site);
                    } else if (insns[i] instanceof InvokeDynamicInsnNode call) {
                        dynamic.add(new AsmSite(new Site(origin, "<invokedynamic>", call.name, call.desc, line),
                                bytecodeOrigin, inLoop[i]));
                    }
                }
            }
        }
        return new Scan(calls, loops, originalCalls, dynamic);
    }

    private static Map<String, String> lambdaOrigins(ClassNode type) {
        Map<String, MethodNode> methods = new HashMap<>();
        for (MethodNode method : type.methods) {
            methods.put(method.name + method.desc, method);
        }
        Map<String, String> origins = new HashMap<>();
        for (MethodNode method : type.methods) {
            String origin = type.name + "." + method.name + method.desc;
            for (AbstractInsnNode insn : method.instructions) {
                if (!(insn instanceof InvokeDynamicInsnNode dynamic)
                        || !dynamic.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")) continue;
                for (Object argument : dynamic.bsmArgs) {
                    if (!(argument instanceof Handle handle) || !handle.getOwner().equals(type.name)) continue;
                    MethodNode target = methods.get(handle.getName() + handle.getDesc());
                    if (target == null || (target.access & Opcodes.ACC_SYNTHETIC) == 0
                            || !target.name.startsWith("lambda$")) continue;
                    String lambda = type.name + "." + target.name + target.desc;
                    String previous = origins.putIfAbsent(lambda, origin);
                    assertTrue(previous == null || previous.equals(origin), "ambiguous lambda origin: " + lambda);
                }
            }
        }
        return origins;
    }

    private static String enclosingOrigin(String origin, Map<String, String> lambdaOrigins) {
        Set<String> visited = new TreeSet<>();
        while (lambdaOrigins.containsKey(origin)) {
            assertTrue(visited.add(origin), "cyclic lambda origins: " + origin);
            origin = lambdaOrigins.get(origin);
        }
        return origin;
    }

    private static List<LabelNode> targets(AbstractInsnNode insn) {
        if (insn instanceof JumpInsnNode jump) return List.of(jump.label);
        if (insn instanceof TableSwitchInsnNode table) {
            List<LabelNode> result = new ArrayList<>(table.labels);
            result.add(table.dflt);
            return result;
        }
        if (insn instanceof LookupSwitchInsnNode lookup) {
            List<LabelNode> result = new ArrayList<>(lookup.labels);
            result.add(lookup.dflt);
            return result;
        }
        return List.of();
    }

    private static void compare(String label, Scan scan, JavaClasses classes) {
        Set<Site> arch = new TreeSet<>();
        for (JavaClass type : classes) {
            type.getCodeUnits().forEach(unit -> {
                unit.getMethodCallsFromSelf().forEach(call -> arch.add(site(call)));
                unit.getConstructorCallsFromSelf().forEach(call -> arch.add(site(call)));
            });
        }
        assertFalse(arch.isEmpty(), "ArchUnit found no calls in " + label);
        Set<Site> missing = new TreeSet<>(arch);
        missing.removeAll(scan.calls());
        Set<Site> extra = new TreeSet<>(scan.calls());
        extra.removeAll(arch);
        System.out.println("SPIKE " + label + " ArchUnit-only=" + missing.size() + " " + missing);
        System.out.println("SPIKE " + label + " ASM-only=" + extra.size() + " " + extra);
        System.out.println("SPIKE " + label + " invokedynamic=" + scan.dynamic().size());
        assertTrue(missing.isEmpty(), () -> "ASM missed ArchUnit calls: " + missing);
        assertTrue(extra.isEmpty(), () -> "ArchUnit missed ASM calls: " + extra);
    }

    private static Site site(JavaCall<?> call) {
        var origin = call.getOrigin();
        var target = call.getTarget();
        String originName = origin.getOwner().getName().replace('.', '/') + "." + origin.getName()
                + descriptor(origin.getRawParameterTypes(), origin.getRawReturnType());
        return new Site(originName, target.getOwner().getName().replace('.', '/'), target.getName(),
                descriptor(target.getRawParameterTypes(), target.getRawReturnType()), call.getLineNumber());
    }

    private static String nameAndLine(Site site) {
        return site.name() + "@" + site.line();
    }

    private static String descriptor(List<JavaClass> parameters, JavaClass result) {
        return "(" + parameters.stream().map(LoopCallSiteSpikeTest::typeDescriptor).collect(Collectors.joining())
                + ")" + typeDescriptor(result);
    }

    private static String typeDescriptor(JavaClass type) {
        String name = type.getName();
        return switch (name) {
            case "void" -> "V";
            case "boolean" -> "Z";
            case "byte" -> "B";
            case "char" -> "C";
            case "short" -> "S";
            case "int" -> "I";
            case "long" -> "J";
            case "float" -> "F";
            case "double" -> "D";
            default -> name.startsWith("[") ? name.replace('.', '/') : "L" + name.replace('.', '/') + ";";
        };
    }
}
