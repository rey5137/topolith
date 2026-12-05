package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.core.Incubating;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import java.io.IOException;
import java.util.Optional;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

/** Symbolic calls only; no application class loading or loop findings. */
@Incubating
public final class CallSiteIndex {
    public record Method(String owner, String name, String descriptor) { }

    /** instructionIndex belongs to bytecodeOrigin; origin follows D-219 through lambda bodies. */
    public record CallSite(Method target, Method origin, Method bytecodeOrigin, int instructionIndex,
                           boolean insideBackwardBranch, boolean inLoop) { }

    /** implementation is null for non-LambdaMetafactory sites; method references occur only here. */
    public record DynamicSite(String name, String descriptor, Method bootstrap, Method implementation,
                              Method origin, Method bytecodeOrigin, int instructionIndex,
                              boolean insideBackwardBranch, boolean inLoop) { }

    public record ClassSites(String source, String name, List<CallSite> calls, List<DynamicSite> dynamic) {
        public ClassSites {
            calls = List.copyOf(calls);
            dynamic = List.copyOf(dynamic);
        }
    }

    private record Creation(Method parent, boolean inLoop) { }

    private final List<ClassSites> classes;

    private final ClassPathModel model;
    private final Map<String, Optional<ClassSites>> loaded = new HashMap<>();
    private final Set<String> unreadable = new TreeSet<>();

    public CallSiteIndex(ClassPathModel model) throws IOException {
        this.model = model;
        List<ClassSites> indexed = new ArrayList<>();
        for (var compiled : model.classes()) {
            if (compiled.hostOutput() || model.modules().stream().anyMatch(module ->
                    compiled.name().startsWith(module.packageName().replace('.', '/') + "/"))) {
                load(compiled).ifPresent(indexed::add);
            }
        }
        classes = List.copyOf(indexed);
    }

    /** Dependency bytecode is parsed only if analysis requests it. */
    public Optional<ClassSites> lookup(String name) throws IOException {
        if (loaded.containsKey(name)) return loaded.get(name);
        for (var compiled : model.classes()) {
            if (compiled.name().equals(name)) return load(compiled);
        }
        return Optional.empty();
    }

    public int skippedClasses() { return unreadable.size(); }

    /** Binary names (dotted) of the classes ASM could not read, sorted. */
    public List<String> unreadableClasses() { return List.copyOf(unreadable); }

    void markUnreadable(String internalName) { unreadable.add(internalName.replace('/', '.')); }

    private Optional<ClassSites> load(ClassPathModel.CompiledClass compiled) throws IOException {
        if (loaded.containsKey(compiled.name())) return loaded.get(compiled.name());
        ClassNode type = new ClassNode();
        byte[] bytes = compiled.bytes();
        boolean readable = true;
        try {
            new ClassReader(bytes).accept(type, 0);
        } catch (RuntimeException corrupt) {
            markUnreadable(compiled.name());
            readable = false;
        }
        Optional<ClassSites> result = readable ? Optional.of(scan(compiled, type)) : Optional.empty();
        loaded.put(compiled.name(), result);
        return result;
    }

    public List<ClassSites> classes() {
        return classes;
    }

    private static ClassSites scan(ClassPathModel.CompiledClass compiled, ClassNode type) {
        Map<Method, Creation> creations = new HashMap<>();
        Map<Method, boolean[]> loops = new HashMap<>();
        Set<Method> lambdas = new HashSet<>();
        for (MethodNode method : type.methods) {
            if (method.name.startsWith("lambda$") && (method.access & org.objectweb.asm.Opcodes.ACC_SYNTHETIC) != 0) {
                lambdas.add(method(type.name, method));
            }
        }
        for (MethodNode method : type.methods) {
            Method origin = method(type.name, method);
            boolean[] flags = backwardBranches(method);
            loops.put(origin, flags);
            AbstractInsnNode[] instructions = method.instructions.toArray();
            for (int i = 0; i < instructions.length; i++) {
                if (instructions[i] instanceof InvokeDynamicInsnNode dynamic) {
                    Method target = implementation(dynamic);
                    // Serializable lambda reconstruction repeats its creation site outside the source method.
                    if (lambdas.contains(target) && !method.name.equals("$deserializeLambda$")) {
                        creations.put(target, new Creation(origin, flags[i]));
                    }
                }
            }
        }
        List<CallSite> calls = new ArrayList<>();
        List<DynamicSite> dynamic = new ArrayList<>();
        for (MethodNode method : type.methods) {
            if (method.name.equals("$deserializeLambda$")) continue;
            Method bytecode = method(type.name, method);
            Method origin = bytecode;
            boolean enclosingLoop = false;
            Set<Method> seen = new HashSet<>();
            while (creations.containsKey(origin) && seen.add(origin)) {
                Creation creation = creations.get(origin);
                enclosingLoop |= creation.inLoop();
                origin = creation.parent();
            }
            AbstractInsnNode[] instructions = method.instructions.toArray();
            for (int i = 0; i < instructions.length; i++) {
                boolean backward = loops.get(bytecode)[i];
                if (instructions[i] instanceof MethodInsnNode call) {
                    calls.add(new CallSite(new Method(call.owner, call.name, call.desc), origin, bytecode, i,
                            backward, backward || enclosingLoop));
                } else if (instructions[i] instanceof InvokeDynamicInsnNode call) {
                    dynamic.add(new DynamicSite(call.name, call.desc, method(call.bsm), implementation(call),
                            origin, bytecode, i, backward, backward || enclosingLoop));
                }
            }
        }
        return new ClassSites(compiled.source(), type.name, calls, dynamic);
    }

    private static Method method(String owner, MethodNode method) {
        return new Method(owner, method.name, method.desc);
    }

    private static Method method(Handle handle) {
        return new Method(handle.getOwner(), handle.getName(), handle.getDesc());
    }

    private static Method implementation(InvokeDynamicInsnNode call) {
        if (call.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                && (call.bsm.getName().equals("metafactory") || call.bsm.getName().equals("altMetafactory"))
                && call.bsmArgs.length > 1 && call.bsmArgs[1] instanceof Handle target) {
            return method(target);
        }
        return null;
    }

    private static boolean[] backwardBranches(MethodNode method) {
        AbstractInsnNode[] instructions = method.instructions.toArray();
        boolean[] flags = new boolean[instructions.length];
        for (int i = 0; i < instructions.length; i++) {
            for (LabelNode target : targets(instructions[i])) {
                int start = method.instructions.indexOf(target);
                if (start >= 0 && start <= i) {
                    for (int j = start; j <= i; j++) flags[j] = true;
                }
            }
        }
        return flags;
    }

    private static List<LabelNode> targets(AbstractInsnNode instruction) {
        if (instruction instanceof JumpInsnNode jump) return List.of(jump.label);
        if (instruction instanceof TableSwitchInsnNode table) {
            List<LabelNode> targets = new ArrayList<>(table.labels);
            targets.add(table.dflt);
            return targets;
        }
        if (instruction instanceof LookupSwitchInsnNode lookup) {
            List<LabelNode> targets = new ArrayList<>(lookup.labels);
            targets.add(lookup.dflt);
            return targets;
        }
        return List.of();
    }
}
