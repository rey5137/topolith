package io.github.rey5137.topolith.tooling.internal;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.BoundaryBaseline.TablePair;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.ProhibitedTypes;
import io.github.rey5137.topolith.core.internal.MigrationTableNames.Table;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Only evidence allowed by R-REP-04 becomes a blocker; near misses of the same kinds are costs (D-224). */
@Incubating
public final class BlockerFindings {
    private final ClassPathModel model;
    private final ModuleDescriptor moved;
    private final CallSiteIndex calls;
    private final Set<String> colocatedPeers;
    private final BytecodeIndex types;
    private final List<ApiDescriptor> apis = new ArrayList<>();
    private final Set<Finding> findings = new HashSet<>();
    private List<ClassNode> interfaces;

    private BlockerFindings(ClassPathModel model, ModuleDescriptor moved, CallSiteIndex calls,
                         Set<String> colocatedPeers) throws IOException {
        this.model = model;
        this.moved = moved;
        this.calls = calls;
        this.colocatedPeers = colocatedPeers;
        types = new BytecodeIndex(model, calls);
        model.modules().forEach(module -> apis.add(module.api()));
        apis.addAll(model.apis());
    }

    public static List<Finding> analyze(ClassPathModel model, ModuleDescriptor moved, CallSiteIndex calls,
                                        Set<String> colocatedPeers) throws IOException {
        BlockerFindings analysis = new BlockerFindings(model, moved, calls, colocatedPeers);
        analysis.frozen();
        analysis.prohibited();
        analysis.unroutable();
        analysis.tables();
        return List.copyOf(analysis.findings);
    }

    private record TableSite(String module, String dataSource, String table, String owner, String callSite) { }

    private record TableHits(BigInteger count, boolean frozen) {
        TableHits merge(TableHits other) {
            return new TableHits(count.add(other.count()), frozen && other.frozen());
        }
    }

    static List<Finding> recordedTables(ClassPathModel model, String module, Set<String> colocatedPeers,
                                        Map<SqlHitEvidence.Key, BigInteger> hits) {
        Map<String, Set<TablePair>> baselines = new HashMap<>();
        Map<TableSite, TableHits> sites = new LinkedHashMap<>();
        hits.forEach((hit, count) -> {
            boolean boundary = module.equals(hit.module()) || module.equals(hit.owner());
            if (!boundary || colocatedPeers.contains(hit.module()) || colocatedPeers.contains(hit.owner())) return;
            var pair = new TablePair(hit.module(), hit.singleDataSource() ? null : hit.dataSource(), hit.table());
            boolean frozen = baselines.computeIfAbsent(hit.module(), model::recordedBaseline).contains(pair);
            var site = new TableSite(hit.module(), hit.dataSource(), hit.table(), hit.owner(), hit.callSite());
            sites.merge(site, new TableHits(count, frozen), TableHits::merge);
        });
        return sites.entrySet().stream().map(entry -> {
            TableSite site = entry.getKey();
            TableHits measured = entry.getValue();
            return new Finding(Kind.SHARED_TABLE, measured.frozen() ? Severity.COST : Severity.BLOCKER,
                    evidence("source", "recorded", "module", site.module(), "data-source", site.dataSource(),
                            "table", site.table(), "owner", site.owner(), "call-site", site.callSite(),
                            "count", measured.count().toString()), List.of(), List.of(),
                    "Recorded SQL crosses the extraction boundary to access another module's table.",
                    "Access the table through its owner.");
        }).toList();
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
        add(kind, Severity.BLOCKER, evidence, classes, members, message, fix);
    }

    /** A cost here is evidence of the blocker's kind that Topolith does not enforce, so it cannot block (D-224). */
    private void add(Kind kind, Severity severity, Map<String, String> evidence, List<String> classes,
                     List<String> members, String message, String fix) {
        findings.add(new Finding(kind, severity, evidence, classes.stream().distinct().toList(), members,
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
                        || colocatedPeers.contains(fromOwner) || colocatedPeers.contains(toOwner)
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
        // R-ARCH-02 checks a listened event only when some descriptor publishes it (D-208)
        Set<String> published = new HashSet<>();
        apis.forEach(api -> published.addAll(api.publishes()));
        Set<String> events = new TreeSet<>(moved.publishes());
        moved.listens().stream().filter(published::contains).forEach(events::add);
        apis.stream().filter(api -> api.id().equals(moved.id())).forEach(api -> {
            events.addAll(api.publishes());
            api.listens().stream().filter(published::contains).forEach(events::add);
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

    private boolean http(List<AnnotationNode> annotations) throws IOException {
        for (String name : List.of("HttpExchange", "GetExchange", "PostExchange", "PutExchange", "DeleteExchange",
                "PatchExchange")) {
            String target = "Lorg/springframework/web/service/annotation/" + name + ";";
            if (annotated(annotations, target, new HashSet<>())) return true;
        }
        return false;
    }

    /** As the runtime's client check (TL0026): {@code @HttpExchange} on the interface or on any of its methods. */
    private boolean exchange(ClassNode type) throws IOException {
        if (http(type.visibleAnnotations)) return true;
        for (ClassNode parent : types.hierarchy(type)) {
            for (MethodNode method : parent.methods) {
                if (http(method.visibleAnnotations)) return true;
            }
        }
        return false;
    }

    /** Host-output, module-package and API-package interfaces: where a D-49 HTTP interface can be seen. */
    private List<ClassNode> interfaces() throws IOException {
        if (interfaces != null) return interfaces;
        Set<String> packages = new HashSet<>();
        apis.forEach(api -> packages.addAll(api.apiPackages()));
        Map<String, ClassNode> found = new TreeMap<>(types.localClasses());
        for (var compiled : model.classes()) {
            if (!found.containsKey(compiled.name()) && packages.contains(BytecodeIndex.pkg(compiled.name()))) {
                ClassNode node = types.get(compiled.name());
                if (node != null) found.put(node.name, node);
            }
        }
        interfaces = found.values().stream().filter(node -> (node.access & Opcodes.ACC_INTERFACE) != 0).toList();
        return interfaces;
    }

    /** The interfaces extending the contract that carry {@code @HttpExchange}: D-49 HTTP interfaces. */
    private Set<String> httpInterfaces(ClassNode contract) throws IOException {
        Set<String> result = new TreeSet<>();
        for (ClassNode node : interfaces()) {
            if (!node.name.equals(contract.name) && exchange(node)
                    && types.hierarchy(node).stream().anyMatch(parent -> parent.name.equals(contract.name))) {
                result.add(binary(node.name));
            }
        }
        return result;
    }

    /**
     * The contracts the moved module's {@code @TopolithModule} lists in {@code provides}, read as the runtime does:
     * the union over every {@code package-info} of the module package, as when the package is split across jars.
     */
    private Set<String> listed() throws IOException {
        String name = moved.packageName().replace('.', '/') + "/package-info";
        Set<String> result = new TreeSet<>();
        for (var compiled : model.classes()) {
            ClassNode info = compiled.name().equals(name) ? types.read(compiled) : null;
            AnnotationNode declaration = info == null ? null : BytecodeIndex.annotation(info, BytecodeIndex.MODULE);
            if (declaration != null && moved.id().equals(BytecodeIndex.value(declaration, "id"))) {
                result.addAll(BytecodeIndex.values(declaration, "provides"));
            }
        }
        result.retainAll(provided(moved.id()));
        return result;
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

    /**
     * As the runtime's route coverage (TL0044): a module controller implements the method and the method is mapped,
     * by a {@code @RequestMapping} or {@code @HttpExchange} family annotation on any declaration of it in the
     * controller's type hierarchy. A method with neither is no handler method, even on a mapped HTTP interface.
     */
    private boolean served(ClassNode contract, String key) throws IOException {
        for (ClassNode node : types.localClasses().values()) {
            if (!BytecodeIndex.inside(node, moved.packageName()) || !BytecodeIndex.concrete(node)) continue;
            List<ClassNode> hierarchy = types.hierarchy(node);
            if (hierarchy.stream().noneMatch(parent -> parent.name.equals(contract.name)) || !handler(node)) continue;
            boolean implemented = false;
            boolean mapped = false;
            for (ClassNode parent : hierarchy) {
                for (MethodNode method : parent.methods) {
                    if (!methodKey(method).equals(key)) continue;
                    implemented |= (method.access & Opcodes.ACC_ABSTRACT) == 0;
                    mapped |= mapping(method.visibleAnnotations) || http(method.visibleAnnotations);
                }
            }
            if (implemented && mapped) return true;
        }
        return false;
    }

    private boolean mapping(List<AnnotationNode> annotations) throws IOException {
        return annotated(annotations, "Lorg/springframework/web/bind/annotation/RequestMapping;", new HashSet<>());
    }

    /**
     * The moved module runs exposed, so a remote host calls it through a client (D-224). A listed contract method
     * fails startup only without its own {@code @HttpExchange}, since D-125 registers its route (TL0026). An inferred
     * one fails without a module handler (TL0044), or when neither the contract nor an interface extending it carries
     * {@code @HttpExchange} (TL0026's client check); a D-49 HTTP interface, or a controller-mapped method the contract
     * leaves unannotated, is a cost.
     */
    private void unroutable() throws IOException {
        Set<String> listed = listed();
        for (String name : provided(moved.id())) {
            ClassNode contract = type(name);
            if (contract == null) continue;
            boolean carries = listed.contains(name) || exchange(contract);
            Set<String> mapped = carries ? Set.of() : httpInterfaces(contract);
            List<String> methods = new ArrayList<>();
            List<String> unannotated = new ArrayList<>();
            List<String> unchecked = new ArrayList<>();
            for (var entry : abstractMethods(contract).entrySet()) {
                String member = name + "#" + entry.getValue().name + entry.getValue().desc;
                Map<String, String> evidence = evidence("contract", name, "member", member);
                methods.add(member);
                if (!http(entry.getValue().visibleAnnotations)) unannotated.add(member);
                if (listed.contains(name)) {
                    if (unannotated.contains(member)) add(Kind.UNROUTABLE_CONTRACT, evidence, List.of(name),
                            List.of(member), "listed contract method has no @HttpExchange-family annotation (TL0026).",
                            "Annotate the contract method with an @HttpExchange-family annotation.");
                    continue;
                }
                List<String> reasons = new ArrayList<>();
                List<String> fixes = new ArrayList<>();
                if (!carries && mapped.isEmpty()) {
                    reasons.add("no @HttpExchange-family annotation on the contract or an interface extending it "
                            + "(TL0026)");
                    fixes.add("annotate the contract method with @HttpExchange, or map an HTTP interface extending "
                            + "the contract with topolith.modules." + moved.id() + ".remote.http-interface." + name
                            + " (D-49)");
                }
                if (!served(contract, entry.getKey())) {
                    reasons.add("no mapped module controller method (TL0044)");
                    fixes.add("implement and map the method in a module controller");
                } else if (unannotated.contains(member)) {
                    unchecked.add(member);
                }
                if (!reasons.isEmpty()) add(Kind.UNROUTABLE_CONTRACT, evidence, List.of(name), List.of(member),
                        String.join("; ", reasons) + ".", capitalized(String.join("; ", fixes)) + ".");
            }
            if (listed.contains(name)) continue;
            for (String httpInterface : mapped) {
                add(Kind.UNROUTABLE_CONTRACT, Severity.COST, evidence("contract", name,
                                "http-interface", httpInterface), List.of(name, httpInterface), methods,
                        "contract carries no @HttpExchange; a remote client needs its HTTP interface "
                                + httpInterface + " (D-49).",
                        "Set topolith.modules." + moved.id() + ".remote.http-interface." + name + "="
                                + httpInterface + " on every host that calls the moved module.");
            }
            if (carries && !unchecked.isEmpty()) add(Kind.UNROUTABLE_CONTRACT, Severity.COST,
                    evidence("contract", name), List.of(name), unchecked,
                    "contract methods without an @HttpExchange-family annotation cannot be called by a remote "
                            + "client; Topolith does not check this at startup when a module controller maps the "
                            + "method itself.",
                    "Annotate each contract method in members with an @HttpExchange-family annotation.");
        }
    }

    private static String capitalized(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private Table table(ClassNode node) {
        var entity = BytecodeIndex.annotation(node, "Ljakarta/persistence/Entity;");
        if (entity == null) return null;
        var table = BytecodeIndex.annotation(node, "Ljakarta/persistence/Table;");
        var name = Name.mapped(BytecodeIndex.value(table, "catalog"), BytecodeIndex.value(table, "schema"),
                BytecodeIndex.value(table, "name"), BytecodeIndex.value(entity, "name"), () -> entitySimpleName(node));
        return new Table(name.catalog(), name.schema(), name.table());
    }

    private static String entitySimpleName(ClassNode node) {
        for (var inner : node.innerClasses) {
            if (node.name.equals(inner.name) && inner.innerName != null) return inner.innerName;
        }
        return node.name.substring(node.name.lastIndexOf('/') + 1);
    }

    /**
     * BLOCKER when the names match exactly, catalog and schema included; COST when they match but one side leaves
     * out a catalog or schema the other names (the default schema is not visible) or either names a {@code ${...}}
     * placeholder (its value is not visible); null otherwise (D-224).
     */
    private static Severity match(Table left, Table right) {
        if (right == null || !left.name().equals(right.name())) return null;
        Severity result = Severity.BLOCKER;
        for (var parts : List.of(List.of(left.catalog(), right.catalog()), List.of(left.schema(), right.schema()))) {
            String one = parts.get(0);
            String other = parts.get(1);
            if (one.isEmpty() && other.isEmpty()) continue;
            if (one.isEmpty() || other.isEmpty() || one.contains("${") || other.contains("${")) {
                result = Severity.COST;
            } else if (!one.equals(other)) {
                return null;
            }
        }
        return result;
    }

    private static String possibly(Severity severity, Table own, Table other) {
        if (severity == Severity.BLOCKER) return "";
        String placeholder = own.placeholder().isEmpty() ? other.placeholder() : own.placeholder();
        return " (as '" + other + "'; " + (placeholder.isEmpty() ? "the default catalog and schema are not visible"
                : "the placeholder '" + placeholder + "' is not resolved") + ", so this is a possible match)";
    }

    private void tables() {
        for (ClassNode entity : types.localClasses().values()) {
            if (!moved.id().equals(owner(entity.name))) continue;
            Table table = table(entity);
            if (table == null) continue;
            String name = table.toString();
            for (ClassNode other : types.localClasses().values()) {
                String otherOwner = owner(other.name);
                if (otherOwner == null || otherOwner.equals(moved.id()) || colocatedPeers.contains(otherOwner)) {
                    continue;
                }
                Table otherTable = table(other);
                Severity severity = match(table, otherTable);
                if (severity != null) {
                    add(Kind.SHARED_TABLE, severity, evidence("table", name, "entity", binary(entity.name),
                                    "other-entity", binary(other.name)),
                            List.of(binary(entity.name), binary(other.name)), List.of(name),
                            "Entities in different modules map the table '" + name + "'"
                                    + possibly(severity, table, otherTable) + ".",
                            "Give one module ownership of the table and access it through a contract.");
                }
            }
            for (var migration : model.migrations()) {
                if (moved.id().equals(migration.moduleId()) || colocatedPeers.contains(migration.moduleId())) continue;
                Severity severity = null;
                Table touched = null;
                for (Table candidate : MigrationTables.touched(migration)) {
                    Severity found = match(table, candidate);
                    if (found != null && (severity == null || found.compareTo(severity) < 0)) {
                        severity = found;
                        touched = candidate;
                    }
                }
                if (severity != null) {
                    add(Kind.SHARED_TABLE, severity, evidence("table", name, "entity", binary(entity.name),
                                    "migration", migration.path()),
                            List.of(binary(entity.name)), List.of(name, migration.path()),
                            "Outside migration " + migration.path() + " touches module table '" + name + "'"
                                    + possibly(severity, table, touched) + ".",
                            "Move the table migration under db/modules/" + moved.id() + "/.");
                }
            }
        }
    }
}
