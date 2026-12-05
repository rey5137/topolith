package io.github.rey5137.topolith.tooling.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.ProhibitedTypes;
import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Only evidence allowed by R-REP-04 becomes a blocker. */
@Incubating
public final class BlockerFindings {
    private final ClassPathModel model;
    private final ModuleDescriptor moved;
    private final CallSiteIndex calls;
    private final BytecodeIndex types;
    private final List<ApiDescriptor> apis = new ArrayList<>();
    private final Set<Finding> findings = new HashSet<>();

    private BlockerFindings(ClassPathModel model, ModuleDescriptor moved, CallSiteIndex calls) throws IOException {
        this.model = model;
        this.moved = moved;
        this.calls = calls;
        types = new BytecodeIndex(model, calls);
        model.modules().forEach(module -> apis.add(module.api()));
        apis.addAll(model.apis());
    }

    public static List<Finding> analyze(ClassPathModel model, ModuleDescriptor moved, CallSiteIndex calls)
            throws IOException {
        BlockerFindings analysis = new BlockerFindings(model, moved, calls);
        analysis.frozen();
        analysis.prohibited();
        analysis.unroutable();
        analysis.tables();
        return List.copyOf(analysis.findings);
    }

    private String owner(String name) {
        String pkg = BytecodeIndex.pkg(name);
        Set<String> owners = new HashSet<>();
        apis.stream().filter(api -> api.apiPackages().contains(pkg)).forEach(api -> owners.add(api.id()));
        if (!owners.isEmpty()) return owners.size() == 1 ? owners.iterator().next() : null;
        model.modules().stream().filter(module -> name.startsWith(module.packageName().replace('.', '/') + "/"))
                .forEach(module -> owners.add(module.id()));
        return owners.size() == 1 ? owners.iterator().next() : null;
    }

    private boolean api(String name) {
        return apis.stream().anyMatch(api -> api.apiPackages().contains(BytecodeIndex.pkg(name)));
    }

    private static String binary(String name) { return name.replace('/', '.'); }
    private ClassNode type(String name) throws IOException { return types.get(name.replace('.', '/')); }

    /** Evidence roles from alternating key and value arguments, in argument order (D-223). */
    static Map<String, String> evidence(String... keysAndValues) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) result.put(keysAndValues[i], keysAndValues[i + 1]);
        return result;
    }

    private void add(Kind kind, Map<String, String> evidence, List<String> classes, List<String> members,
                     String message, String fix) {
        findings.add(new Finding(kind, Severity.BLOCKER, evidence, classes.stream().distinct().toList(), members,
                message, fix));
    }

    private void frozen() throws IOException {
        for (var baseline : model.baselines()) {
            for (var violation : baseline.violations()) {
                String from = violation.referencing().replace('.', '/');
                String to = violation.referenced().replace('.', '/');
                String fromOwner = owner(from);
                String toOwner = owner(to);
                if (fromOwner == null || toOwner == null || fromOwner.equals(toOwner) || api(to)
                        || !moved.id().equals(fromOwner) && !moved.id().equals(toOwner)
                        || type(from) == null || type(to) == null
                        || !types.referencedTypes(from).contains(to)) continue;
                add(Kind.FROZEN_NON_API_REFERENCE, evidence("from", binary(from), "to", binary(to)),
                        List.of(binary(from), binary(to)), List.of(),
                        violation + " is a frozen non-API dependency across the moved module boundary.",
                        "Replace the dependency with a contract in the target module's API package.");
            }
        }
    }

    private Set<String> provided(String id) {
        Set<String> result = new TreeSet<>();
        apis.stream().filter(api -> api.id().equals(id)).forEach(api -> result.addAll(api.provides()));
        return result;
    }

    private Set<String> contracts() throws IOException {
        Set<String> result = provided(moved.id());
        for (String required : moved.requires()) result.addAll(provided(required));
        for (var sites : calls.classes()) {
            if (!moved.id().equals(owner(sites.name()))) continue;
            List<CallSiteIndex.Method> targets = new ArrayList<>();
            sites.calls().forEach(call -> targets.add(call.target()));
            sites.dynamic().stream().filter(site -> site.implementation() != null)
                    .forEach(site -> targets.add(site.implementation()));
            for (var targetMethod : targets) {
                ClassNode target = type(targetMethod.owner());
                if (target != null && api(target.name) && (target.access & Opcodes.ACC_INTERFACE) != 0
                        && (target.access & Opcodes.ACC_PUBLIC) != 0 && (target.access & Opcodes.ACC_ANNOTATION) == 0
                        && (provided(owner(target.name)).isEmpty()
                                || provided(owner(target.name)).contains(binary(target.name)))) {
                    result.add(binary(target.name));
                }
            }
        }
        return result;
    }

    private void prohibited() throws IOException {
        for (String name : contracts()) {
            ClassNode contract = type(name);
            if (contract == null) continue;
            Set<String> methods = new HashSet<>();
            for (var context : TypeSignatures.hierarchy(types, contract)) {
                ClassNode parent = context.type();
                if (parent.name.equals("java/lang/Object")) continue;
                Set<String> interfaces = TypeSignatures.superTypes(parent.signature);
                interfaces.addAll(parent.interfaces);
                checkTypes("contract", name, "super-interface", interfaces);
                for (MethodNode method : parent.methods) {
                    if (method.name.startsWith("<") || !methods.add(method.name + method.desc)) continue;
                    Set<String> used = TypeSignatures.methodTypes(method.signature, context.variables());
                    addType(used, Type.getReturnType(method.desc));
                    for (Type parameter : Type.getArgumentTypes(method.desc)) addType(used, parameter);
                    checkTypes("contract", name, binary(parent.name) + "#" + method.name + method.desc, used);
                }
            }
        }
        Set<String> events = new TreeSet<>(moved.publishes());
        events.addAll(moved.listens());
        apis.stream().filter(api -> api.id().equals(moved.id())).forEach(api -> {
            events.addAll(api.publishes());
            events.addAll(api.listens());
        });
        for (String name : events) {
            ClassNode event = type(name);
            if (event == null) continue;
            checkTypes("event", name, "event type", Set.of(event.name));
            for (var context : TypeSignatures.hierarchy(types, event)) {
                ClassNode parent = context.type();
                if (parent.name.equals("java/lang/Object")) continue;
                for (var field : parent.fields) {
                    if ((field.access & Opcodes.ACC_STATIC) != 0) continue;
                    Set<String> used = TypeSignatures.types(field.signature, context.variables());
                    addType(used, Type.getType(field.desc));
                    checkTypes("event", name, binary(parent.name) + "#" + field.name, used);
                }
            }
        }
    }

    private void checkTypes(String role, String subject, String member, Set<String> used) throws IOException {
        for (String name : used) {
            ClassNode node = type(name);
            boolean prohibited = ProhibitedTypes.SUPERTYPES.contains(binary(name));
            if (node != null) {
                prohibited |= BytecodeIndex.annotation(node, "L" + ProhibitedTypes.ENTITY_ANNOTATION
                        .replace('.', '/') + ";") != null;
                for (ClassNode parent : types.hierarchy(node)) {
                    prohibited |= ProhibitedTypes.SUPERTYPES.contains(binary(parent.name));
                    for (String iface : parent.interfaces) {
                        prohibited |= ProhibitedTypes.SUPERTYPES.contains(binary(iface));
                    }
                    prohibited |= parent.superName != null
                            && ProhibitedTypes.SUPERTYPES.contains(binary(parent.superName));
                }
            }
            if (prohibited) add(Kind.PROHIBITED_TYPE, evidence(role, subject, "type", binary(name), "member", member),
                    List.of(subject, binary(name)), List.of(member),
                    subject + " exposes prohibited type " + binary(name) + " in " + member + ".",
                    "Replace the prohibited type with an eager value DTO.");
        }
    }

    private static void addType(Set<String> names, Type type) {
        if (type.getSort() == Type.ARRAY) type = type.getElementType();
        if (type.getSort() == Type.OBJECT) names.add(type.getInternalName());
    }

    private static String methodKey(MethodNode method) {
        return method.name + method.desc.substring(0, method.desc.indexOf(')') + 1);
    }

    private Map<String, MethodNode> abstractMethods(ClassNode contract) throws IOException {
        Map<String, MethodNode> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        ClassNode object = type("java.lang.Object");
        for (MethodNode method : object.methods) {
            if (!method.name.startsWith("<")) seen.add(methodKey(method));
        }
        for (ClassNode parent : types.hierarchy(contract)) {
            for (MethodNode method : parent.methods) {
                if (seen.add(methodKey(method)) && (method.access & Opcodes.ACC_ABSTRACT) != 0) {
                    result.put(methodKey(method), method);
                }
            }
        }
        return result;
    }

    private boolean annotated(List<AnnotationNode> annotations, String target, Set<String> seen) throws IOException {
        if (annotations == null) return false;
        for (var annotation : annotations) {
            if (annotation.desc.equals(target)) return true;
            if (!seen.add(annotation.desc)) continue;
            ClassNode meta = type(Type.getType(annotation.desc).getInternalName());
            if (meta != null && annotated(meta.visibleAnnotations, target, seen)) return true;
        }
        return false;
    }

    private boolean http(MethodNode method) throws IOException {
        List<String> family = List.of("HttpExchange", "GetExchange", "PostExchange", "PutExchange",
                "DeleteExchange", "PatchExchange");
        for (String name : family) {
            String target = "Lorg/springframework/web/service/annotation/" + name + ";";
            if (annotated(method.visibleAnnotations, target, new HashSet<>())) return true;
        }
        return false;
    }

    private boolean handler(ClassNode node) throws IOException {
        for (ClassNode parent : types.hierarchy(node)) {
            for (String target : List.of("Lorg/springframework/stereotype/Controller;",
                    "Lorg/springframework/web/bind/annotation/RestController;")) {
                if (annotated(parent.visibleAnnotations, target, new HashSet<>())) return true;
            }
        }
        return false;
    }

    private boolean served(ClassNode contract, String key) throws IOException {
        for (ClassNode node : types.localClasses().values()) {
            if (!BytecodeIndex.inside(node, moved.packageName()) || !BytecodeIndex.concrete(node)) continue;
            List<ClassNode> hierarchy = types.hierarchy(node);
            if (hierarchy.stream().noneMatch(parent -> parent.name.equals(contract.name)) || !handler(node)) continue;
            for (ClassNode parent : hierarchy) {
                for (MethodNode method : parent.methods) {
                    if (methodKey(method).equals(key) && (method.access & Opcodes.ACC_ABSTRACT) == 0) return true;
                }
            }
        }
        return false;
    }

    private void unroutable() throws IOException {
        for (String name : provided(moved.id())) {
            ClassNode contract = type(name);
            if (contract == null) continue;
            for (var entry : abstractMethods(contract).entrySet()) {
                List<String> reasons = new ArrayList<>();
                boolean http = false;
                for (ClassNode parent : types.hierarchy(contract)) {
                    for (MethodNode method : parent.methods) {
                        if (methodKey(method).equals(entry.getKey())) http |= http(method);
                    }
                }
                if (!http) reasons.add("no @HttpExchange-family annotation (TL0026)");
                if (!served(contract, entry.getKey())) reasons.add("no module controller implementation (TL0044)");
                String member = name + "#" + entry.getValue().name + entry.getValue().desc;
                if (!reasons.isEmpty()) add(Kind.UNROUTABLE_CONTRACT, evidence("contract", name, "member", member),
                        List.of(name), List.of(member),
                        String.join("; ", reasons) + ".",
                        "Annotate the contract method with @HttpExchange and implement it in a module controller.");
            }
        }
    }

    private String table(ClassNode node) {
        var entity = BytecodeIndex.annotation(node, "Ljakarta/persistence/Entity;");
        if (entity == null) return null;
        for (var annotation : List.of("Ljakarta/persistence/Table;", "Ljakarta/persistence/Entity;")) {
            String name = BytecodeIndex.value(BytecodeIndex.annotation(node, annotation), "name");
            if (name != null && !name.isEmpty()) return name;
        }
        for (var inner : node.innerClasses) {
            if (node.name.equals(inner.name) && inner.innerName != null) return inner.innerName;
        }
        return node.name.substring(node.name.lastIndexOf('/') + 1);
    }

    private void tables() {
        for (ClassNode entity : types.localClasses().values()) {
            if (!moved.id().equals(owner(entity.name))) continue;
            String table = table(entity);
            if (table == null) continue;
            for (ClassNode other : types.localClasses().values()) {
                String otherOwner = owner(other.name);
                if (otherOwner != null && !otherOwner.equals(moved.id()) && table.equals(table(other))) {
                    add(Kind.SHARED_TABLE, evidence("table", table, "entity", binary(entity.name),
                                    "other-entity", binary(other.name)),
                            List.of(binary(entity.name), binary(other.name)), List.of(table),
                            "Entities in different modules map the exact table '" + table + "'.",
                            "Give one module ownership of the table and access it through a contract.");
                }
            }
            for (var migration : model.migrations()) {
                if (!moved.id().equals(migration.moduleId()) && MigrationTables.touched(migration).contains(table)) {
                    add(Kind.SHARED_TABLE, evidence("table", table, "entity", binary(entity.name),
                                    "migration", migration.path()),
                            List.of(binary(entity.name)), List.of(table, migration.path()),
                            "Outside migration " + migration.path() + " touches module table '" + table + "'.",
                            "Move the table migration under db/modules/" + moved.id() + "/.");
                }
            }
        }
    }
}
