package io.github.rey5137.topolith.tooling.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.signature.SignatureReader;
import org.objectweb.asm.signature.SignatureVisitor;
import org.objectweb.asm.tree.ClassNode;

/** Raw types involved in signatures, retaining substitutions while walking inherited event fields. */
final class TypeSignatures {
    record Context(ClassNode type, Map<String, Set<String>> variables) { }
    private record Parent(String name, List<Set<String>> arguments) { }

    private static final SignatureVisitor IGNORE = new SignatureVisitor(Opcodes.ASM9) { };

    private TypeSignatures() { }

    static Set<String> types(String signature, Map<String, Set<String>> variables) {
        Set<String> names = new TreeSet<>();
        if (signature != null) new SignatureReader(signature).acceptType(collector(names, variables));
        return names;
    }

    static Set<String> methodTypes(String signature, Map<String, Set<String>> enclosing) {
        Set<String> names = new TreeSet<>();
        Map<String, Set<String>> variables = new HashMap<>(enclosing);
        if (signature != null) new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {
            private String parameter;
            @Override public void visitFormalTypeParameter(String name) {
                parameter = name;
                variables.put(name, new TreeSet<>());
            }
            @Override public SignatureVisitor visitClassBound() {
                return collector(variables.get(parameter), variables);
            }
            @Override public SignatureVisitor visitInterfaceBound() {
                return collector(variables.get(parameter), variables);
            }
            @Override public SignatureVisitor visitParameterType() { return collector(names, variables); }
            @Override public SignatureVisitor visitReturnType() { return collector(names, variables); }
            @Override public SignatureVisitor visitExceptionType() { return IGNORE; }
        });
        return names;
    }

    static Set<String> superTypes(String signature) {
        Set<String> names = new TreeSet<>();
        if (signature != null) new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {
            @Override public SignatureVisitor visitClassBound() { return IGNORE; }
            @Override public SignatureVisitor visitInterfaceBound() { return IGNORE; }
            @Override public SignatureVisitor visitSuperclass() { return collector(names, Map.of()); }
            @Override public SignatureVisitor visitInterface() { return collector(names, Map.of()); }
        });
        return names;
    }

    private static SignatureVisitor collector(Set<String> names, Map<String, Set<String>> variables) {
        return new SignatureVisitor(Opcodes.ASM9) {
            private String enclosing;
            @Override public void visitClassType(String name) { enclosing = name; names.add(name); }
            @Override public void visitInnerClassType(String name) {
                enclosing += "$" + name;
                names.add(enclosing);
            }
            @Override public void visitTypeVariable(String name) {
                names.addAll(variables.getOrDefault(name, Set.of()));
            }
            @Override public SignatureVisitor visitTypeArgument(char wildcard) { return collector(names, variables); }
        };
    }

    static List<Context> hierarchy(BytecodeIndex index, ClassNode root) throws IOException {
        List<Context> result = new ArrayList<>();
        collect(index, root, Map.of(), new HashSet<>(), result);
        return result;
    }

    private static Map<String, Set<String>> classVariables(String signature, Map<String, Set<String>> bindings) {
        Map<String, Set<String>> variables = new HashMap<>(bindings);
        if (signature == null) return variables;
        // Repeat for bounds that refer to a later formal parameter.
        int passes = signature.length();
        while (passes-- > 0) {
            Map<String, Set<String>> before = new HashMap<>();
            variables.forEach((name, used) -> before.put(name, new TreeSet<>(used)));
            new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {
                private String parameter;
                @Override public void visitFormalTypeParameter(String name) {
                    parameter = name;
                    variables.computeIfAbsent(name, ignored -> new TreeSet<>());
                }
                @Override public SignatureVisitor visitClassBound() {
                    return bindings.containsKey(parameter) ? IGNORE : collector(variables.get(parameter), variables);
                }
                @Override public SignatureVisitor visitInterfaceBound() { return visitClassBound(); }
                @Override public SignatureVisitor visitSuperclass() { return IGNORE; }
                @Override public SignatureVisitor visitInterface() { return IGNORE; }
            });
            if (before.equals(variables)) break;
        }
        return variables;
    }

    private static void collect(BytecodeIndex index, ClassNode type, Map<String, Set<String>> variables,
                                Set<String> seen, List<Context> result) throws IOException {
        if (type == null || !seen.add(type.name)) return;
        Map<String, Set<String>> resolved = classVariables(type.signature, variables);
        result.add(new Context(type, resolved));
        List<Parent> parents = new ArrayList<>();
        if (type.signature != null) new SignatureReader(type.signature).accept(new SignatureVisitor(Opcodes.ASM9) {
            private SignatureVisitor parent() {
                return new SignatureVisitor(Opcodes.ASM9) {
                    private final List<Set<String>> arguments = new ArrayList<>();
                    private String parentName;
                    @Override public void visitClassType(String name) { parentName = name; }
                    @Override public void visitInnerClassType(String name) { parentName += "$" + name; }
                    @Override public void visitEnd() { parents.add(new Parent(parentName, arguments)); }
                    @Override public SignatureVisitor visitTypeArgument(char wildcard) {
                        Set<String> argument = new TreeSet<>();
                        arguments.add(argument);
                        return collector(argument, resolved);
                    }
                    @Override public void visitTypeArgument() { arguments.add(Set.of()); }
                };
            }
            @Override public SignatureVisitor visitSuperclass() { return parent(); }
            @Override public SignatureVisitor visitInterface() { return parent(); }
        });
        if (parents.isEmpty()) {
            if (type.superName != null) parents.add(new Parent(type.superName, List.of()));
            type.interfaces.forEach(name -> parents.add(new Parent(name, List.of())));
        }
        for (Parent parent : parents) {
            ClassNode node = index.get(parent.name());
            if (node == null) continue;
            List<String> parameters = new ArrayList<>();
            if (node.signature != null) new SignatureReader(node.signature).accept(new SignatureVisitor(Opcodes.ASM9) {
                @Override public void visitFormalTypeParameter(String name) { parameters.add(name); }
            });
            Map<String, Set<String>> bound = new HashMap<>();
            for (int i = 0; i < Math.min(parameters.size(), parent.arguments().size()); i++) {
                bound.put(parameters.get(i), parent.arguments().get(i));
            }
            collect(index, node, bound, seen, result);
        }
    }
}
