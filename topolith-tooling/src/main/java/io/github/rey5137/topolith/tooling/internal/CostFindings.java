package io.github.rey5137.topolith.tooling.internal;

import static io.github.rey5137.topolith.tooling.internal.BlockerFindings.evidence;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.Properties;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import io.github.rey5137.topolith.tooling.internal.CallSiteIndex.Method;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

/** Potential extraction costs and context, never blockers (R-REP-04). */
@Incubating
public final class CostFindings {
    private record Remote(Method target, Method origin, Method bytecodeOrigin, int instruction,
                          boolean backward, boolean inLoop) { }
    private record Pair(String caller, String contract) { }
    private record Site(Method method, int instruction) { }

    private final ClassPathModel model;
    private final ModuleDescriptor moved;
    private final CallSiteIndex calls;
    private final Set<String> colocatedPeers;
    private final BytecodeIndex types;
    private final List<ApiDescriptor> apis = new ArrayList<>();
    private final List<Finding> findings = new ArrayList<>();

    private CostFindings(ClassPathModel model, ModuleDescriptor moved, CallSiteIndex calls,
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
        CostFindings analysis = new CostFindings(model, moved, calls, colocatedPeers);
        analysis.remoteCalls();
        analysis.events();
        analysis.requiredPeers();
        analysis.audienceRoutes();
        return List.copyOf(analysis.findings);
    }

    private String owner(String name) {
        Set<String> owners = new HashSet<>();
        apis.stream().filter(api -> api.apiPackages().contains(BytecodeIndex.pkg(name)))
                .forEach(api -> owners.add(api.id()));
        if (!owners.isEmpty()) return owners.size() == 1 ? owners.iterator().next() : null;
        model.modules().stream().filter(module -> name.startsWith(module.packageName().replace('.', '/') + "/"))
                .forEach(module -> owners.add(module.id()));
        return owners.size() == 1 ? owners.iterator().next() : null;
    }

    private boolean remote(Method caller, Method target) throws IOException {
        String provider = owner(target.owner());
        String callerModule = owner(caller.owner());
        if (provider == null || provider.equals(callerModule)) return false;
        if (!moved.id().equals(provider) && !moved.id().equals(callerModule)) return false;
        if (colocatedPeers.contains(provider) || colocatedPeers.contains(callerModule)) return false;
        if (apis.stream().noneMatch(api -> api.id().equals(provider)
                && api.apiPackages().contains(BytecodeIndex.pkg(target.owner())))) return false;
        ClassNode type = types.get(target.owner());
        if (type == null || (type.access & Opcodes.ACC_INTERFACE) == 0
                || (type.access & Opcodes.ACC_PUBLIC) == 0 || (type.access & Opcodes.ACC_ANNOTATION) != 0) return false;
        var declaration = types.hierarchy(type).stream().flatMap(parent -> parent.methods.stream())
                .filter(node -> node.name.equals(target.name()) && node.desc.equals(target.descriptor()))
                .findFirst();
        if (declaration.isEmpty() || (declaration.get().access & Opcodes.ACC_STATIC) != 0) return false;
        Set<String> provided = new HashSet<>();
        apis.stream().filter(api -> api.id().equals(provider)).forEach(api -> provided.addAll(api.provides()));
        return provided.isEmpty() || provided.contains(binary(target.owner()));
    }

    private void add(Kind kind, Map<String, String> evidence, List<String> classes, List<String> members,
                     String message, String fix) {
        findings.add(new Finding(kind, kind == Kind.REQUIRED_PEER || kind == Kind.AUDIENCE_ROUTE
                ? Severity.INFO : Severity.COST, evidence, classes.stream().distinct().toList(),
                members.stream().distinct().toList(), message, fix));
    }

    private Set<String> events(String module, boolean published) {
        Set<String> result = new TreeSet<>();
        apis.stream().filter(api -> api.id().equals(module))
                .forEach(api -> result.addAll(published ? api.publishes() : api.listens()));
        return result;
    }

    private void events() {
        String infrastructure = " Transports: " + present(Map.of(
                "Kafka", "io.github.rey5137.topolith.events.TopolithKafkaAutoConfiguration$KafkaTransport",
                "AMQP", "io.github.rey5137.topolith.events.TopolithAmqpAutoConfiguration$AmqpTransport",
                "Cloud Stream", "io.github.rey5137.topolith.spring.cloud."
                        + "TopolithStreamAutoConfiguration$StreamTransport"))
                + "; persistent registry: " + present(Map.of(
                "JDBC", "org.springframework.modulith.events.jdbc.JdbcEventPublicationRepository",
                "JPA", "org.springframework.modulith.events.jpa.JpaEventPublicationRepository",
                "MongoDB", "org.springframework.modulith.events.mongodb.MongoDbEventPublicationRepository")) + ".";
        for (boolean outbound : List.of(true, false)) {
            for (String event : events(moved.id(), outbound)) {
                Set<String> peers = new TreeSet<>();
                apis.stream().map(ApiDescriptor::id).filter(id -> !id.equals(moved.id()))
                        .filter(id -> !colocatedPeers.contains(id))
                        .filter(id -> events(id, !outbound).contains(event)).forEach(peers::add);
                if (peers.isEmpty()) continue;
                List<String> members = new ArrayList<>();
                members.add(moved.id() + (outbound ? " publishes " : " listens to ") + event);
                peers.forEach(id -> members.add(id + (outbound ? " listens to " : " publishes ") + event));
                add(Kind.EVENT_BOUNDARY, evidence("event", event, "direction", outbound ? "outbound" : "inbound",
                                "count", Integer.toString(peers.size())), List.of(event), members,
                        event + (outbound ? " outbound from " : " inbound to ") + moved.id()
                                + " crosses the boundary with " + String.join(", ", peers) + "." + infrastructure,
                        "Review transport delivery and persistent publication registry configuration.");
            }
        }
    }

    private String present(Map<String, String> candidates) {
        Set<String> classes = new HashSet<>();
        model.classes().forEach(type -> classes.add(type.name().replace('/', '.')));
        List<String> present = candidates.entrySet().stream().filter(entry -> classes.contains(entry.getValue()))
                .map(Map.Entry::getKey).sorted().toList();
        return present.isEmpty() ? "none found" : String.join(", ", present);
    }

    private void requiredPeers() {
        for (String peer : moved.requires()) {
            List<String> classes = types.localClasses().keySet().stream()
                    .filter(name -> moved.id().equals(owner(name))).map(CostFindings::binary).sorted().toList();
            add(Kind.REQUIRED_PEER, evidence("peer", peer), classes, List.of(moved.id() + " requires " + peer),
                    "Required peer " + peer + " remains a dependency of " + moved.id() + ".",
                    "Provide connectivity and a compatible contract for required peer " + peer + ".");
        }
    }

    private void audienceRoutes() throws IOException {
        Map<String, Set<String>> properties = new HashMap<>();
        for (var resource : model.resources()) {
            if (resource.path().matches("(?:.*/)?application(?:-[^/]*)?\\.properties")) {
                Properties values = new Properties();
                values.load(new ByteArrayInputStream(resource.bytes()));
                values.forEach((key, value) -> properties.computeIfAbsent(key.toString(), ignored -> new TreeSet<>())
                        .add(value.toString()));
            } else if (resource.path().matches("(?:.*/)?application(?:-[^/]*)?\\.ya?ml")) {
                Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
                for (Object document : yaml.loadAll(new ByteArrayInputStream(resource.bytes()))) {
                    flatten("", document, properties);
                }
            }
        }
        for (var handler : types.audienceHandlers(moved.packageName())) {
            List<String> routes = new ArrayList<>();
            for (String audience : handler.audiences()) {
                if (!moved.audiences().contains(audience)) continue;
                Set<String> prefixes = properties.getOrDefault("topolith.audiences." + audience + ".path", Set.of());
                if (prefixes.size() == 1 && literal(prefixes.iterator().next()) && !handler.paths().isEmpty()) {
                    String prefix = prefixes.iterator().next().replaceAll("/+$", "");
                    handler.paths().forEach(path -> routes.add(prefix + "/" + moved.id() + path));
                } else routes.add(audience + " (route unresolved from bytecode and host configuration)");
            }
            if (!routes.isEmpty()) add(Kind.AUDIENCE_ROUTE, evidence("member", member(handler.method())),
                    List.of(binary(handler.method().owner())),
                    List.of(member(handler.method())), "Audience routes " + String.join(", ", routes)
                            + ": gateway target moves to the extracted process.",
                    "Update the gateway target for these audience routes to the extracted process.");
        }
    }

    private static boolean literal(String path) {
        return path.startsWith("/") && !path.contains("$") && !path.contains("#{");
    }

    private static void flatten(String prefix, Object value, Map<String, Set<String>> properties) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, child) -> flatten(prefix.isEmpty() ? key.toString() : prefix + "." + key,
                    child, properties));
        } else if (value instanceof String text) {
            properties.computeIfAbsent(prefix, ignored -> new TreeSet<>()).add(text);
        }
    }

    private void remoteCalls() throws IOException {
        List<Remote> remotes = new ArrayList<>();
        for (var type : calls.classes()) {
            for (var call : type.calls()) {
                if (remote(call.origin(), call.target())) remotes.add(new Remote(call.target(), call.origin(),
                        call.bytecodeOrigin(), call.instructionIndex(), call.insideBackwardBranch(), call.inLoop()));
            }
            for (var call : type.dynamic()) {
                if (call.implementation() != null && remote(call.origin(), call.implementation())) {
                    remotes.add(new Remote(call.implementation(), call.origin(), call.bytecodeOrigin(),
                            call.instructionIndex(), call.insideBackwardBranch(), call.inLoop()));
                }
            }
        }
        Map<Pair, List<Remote>> groups = new LinkedHashMap<>();
        Map<Method, List<Remote>> methods = new LinkedHashMap<>();
        for (var call : remotes) {
            groups.computeIfAbsent(new Pair(call.origin().owner(), call.target().owner()), key -> new ArrayList<>())
                    .add(call);
            methods.computeIfAbsent(call.origin(), key -> new ArrayList<>()).add(call);
        }
        groups.forEach((pair, sites) -> add(Kind.REMOTE_CALL_SITE, evidence("caller", binary(pair.caller()),
                        "callee", binary(pair.contract()), "count", Integer.toString(sites.size())),
                List.of(binary(pair.caller()), binary(pair.contract())),
                sites.stream().map(site -> member(site.origin())).toList(),
                sites.size() + " call sites from " + binary(pair.caller()) + " to " + binary(pair.contract())
                        + " become remote.", "Review latency and batch calls across the extracted boundary."));
        for (var entry : methods.entrySet()) {
            if (!transactional(entry.getKey())) continue;
            List<String> classes = new ArrayList<>(List.of(binary(entry.getKey().owner())));
            entry.getValue().forEach(call -> classes.add(binary(call.target().owner())));
            add(Kind.TRANSACTIONAL_BOUNDARY, evidence("caller", binary(entry.getKey().owner()),
                            "member", member(entry.getKey()), "count", Integer.toString(entry.getValue().size())),
                    classes, List.of(member(entry.getKey())),
                    member(entry.getKey()) + " makes remote calls from a transactional method or class.",
                    "Use compensation: the caller cannot roll back the callee across the extracted boundary.");
        }
        if (remotes.isEmpty()) return;
        Map<Site, String> iterations = iterationArguments();
        Map<Method, String> lambdaLoops = new HashMap<>();
        boolean changed;
        do {
            changed = false;
            for (var type : calls.classes()) {
                for (var site : type.dynamic()) {
                    if (site.implementation() == null) continue;
                    String reason = iterations.get(new Site(site.bytecodeOrigin(), site.instructionIndex()));
                    if (reason == null) reason = lambdaLoops.get(site.bytecodeOrigin());
                    if (reason != null && site.implementation().name().startsWith("lambda$")
                            && lambdaLoops.putIfAbsent(site.implementation(), reason) == null) changed = true;
                }
            }
        } while (changed);
        for (var call : remotes) {
            String reason = iterations.get(new Site(call.bytecodeOrigin(), call.instruction()));
            if (reason == null) reason = lambdaLoops.get(call.bytecodeOrigin());
            if (call.inLoop()) reason = call.backward() ? "backward branch"
                    : "lambda created inside a backward branch";
            if (reason == null) continue;
            add(Kind.CALL_IN_LOOP, evidence("caller", binary(call.origin().owner()),
                            "callee", binary(call.target().owner()), "member", member(call.origin())),
                    List.of(binary(call.origin().owner()), binary(call.target().owner())),
                    List.of(member(call.origin())), "Remote call at " + member(call.bytecodeOrigin())
                            + " instruction " + call.instruction() + " is in a loop: " + reason + ".",
                    "Batch remote work or move it outside the loop to avoid repeated network calls.");
        }
    }

    private boolean transactional(Method method) throws IOException {
        ClassNode type = types.get(method.owner());
        if (type == null) return false;
        String parameters = method.descriptor().substring(0, method.descriptor().indexOf(')') + 1);
        for (ClassNode parent : types.hierarchy(type)) {
            if (transactional(parent.visibleAnnotations) || transactional(parent.invisibleAnnotations)) return true;
            if (parent.methods.stream().filter(node -> node.name.equals(method.name())
                            && node.desc.startsWith(parameters)
                            && (parent == type || (node.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) == 0))
                    .anyMatch(node -> transactional(node.visibleAnnotations)
                            || transactional(node.invisibleAnnotations))) return true;
        }
        return false;
    }

    private static boolean transactional(List<AnnotationNode> annotations) {
        return annotations != null && annotations.stream().anyMatch(annotation -> annotation.desc.equals(
                "Lorg/springframework/transaction/annotation/Transactional;")
                || annotation.desc.equals("Ljakarta/transaction/Transactional;"));
    }

    private boolean iteration(Method method, Set<String> seen) throws IOException {
        if (!seen.add(method.owner())) return false;
        ClassNode type = types.get(method.owner());
        if (method.owner().startsWith("java/util/stream/") && type != null
                && type.methods.stream().anyMatch(node -> node.name.equals(method.name())
                        && node.desc.equals(method.descriptor()))) return true;
        if (method.owner().equals("java/lang/Iterable") && method.name().equals("forEach")
                && method.descriptor().equals("(Ljava/util/function/Consumer;)V")) return true;
        if (method.owner().equals("java/util/Map") && method.name().equals("forEach")
                && method.descriptor().equals("(Ljava/util/function/BiConsumer;)V")) return true;
        if (method.owner().equals("java/util/Iterator") && method.name().equals("forEachRemaining")
                && method.descriptor().equals("(Ljava/util/function/Consumer;)V")) return true;
        if (type == null) return false;
        List<String> parents = new ArrayList<>(type.interfaces);
        if (type.superName != null) parents.add(type.superName);
        for (String parent : parents) {
            if (iteration(new Method(parent, method.name(), method.descriptor()), seen)) return true;
        }
        return false;
    }

    private Map<Site, String> iterationArguments() throws IOException {
        Map<Site, String> result = new HashMap<>();
        Map<String, ClassPathModel.CompiledClass> compiled = new HashMap<>();
        model.classes().forEach(type -> compiled.putIfAbsent(type.name(), type));
        for (var sites : calls.classes()) {
            Map<Site, String> targets = new HashMap<>();
            for (var call : sites.calls()) {
                if (iteration(call.target(), new HashSet<>())) targets.put(
                        new Site(call.bytecodeOrigin(), call.instructionIndex()),
                        "JDK iteration " + member(call.target()));
            }
            if (targets.isEmpty()) continue;
            ClassNode type = new ClassNode();
            new ClassReader(compiled.get(sites.name()).bytes()).accept(type, ClassReader.EXPAND_FRAMES);
            for (var method : type.methods) {
                Method origin = new Method(type.name, method.name, method.desc);
                var analyzer = new CallbackArguments(origin, method.access, targets, result);
                for (int i = 0; i < method.instructions.size(); i++) {
                    analyzer.instruction = i;
                    method.instructions.get(i).accept(analyzer);
                }
            }
        }
        return result;
    }

    // AnalyzerAdapter tracks stack slots without resolving application classes. Tokens mark direct arguments;
    // storing a callback in a local ends that direct expression (D-219).
    private static final class CallbackArguments extends AnalyzerAdapter {
        private static final String TOKEN = "topolith/callback/";
        private final Method method;
        private final Map<Site, String> targets;
        private final Map<Site, String> result;
        private final Map<Label, List<Object>> branches = new HashMap<>();
        private int instruction;

        CallbackArguments(Method method, int access, Map<Site, String> targets, Map<Site, String> result) {
            super(Opcodes.ASM9, method.owner(), access, method.name(), method.descriptor(), null);
            this.method = method;
            this.targets = targets;
            this.result = result;
        }

        private static boolean callback(Object value) {
            return value instanceof String text && text.startsWith(TOKEN);
        }

        private static List<Object> merge(List<Object> left, List<Object> right) {
            if (left == null) return right == null ? null : new ArrayList<>(right);
            List<Object> merged = new ArrayList<>(left);
            if (right == null || left.size() != right.size()) return merged;
            for (int i = 0; i < merged.size(); i++) {
                Object value = right.get(i);
                if (!callback(value)) continue;
                Set<String> tokens = new TreeSet<>(List.of(value.toString().split(",")));
                if (callback(merged.get(i))) tokens.addAll(List.of(merged.get(i).toString().split(",")));
                merged.set(i, String.join(",", tokens));
            }
            return merged;
        }

        private void branch(Label label, List<Object> values) {
            branches.put(label, merge(branches.get(label), values));
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            List<Object> before = stack == null ? null : new ArrayList<>(stack);
            super.visitJumpInsn(opcode, label);
            branch(label, opcode == Opcodes.GOTO ? before : stack);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label defaultLabel, Label... labels) {
            List<Object> values = stack == null ? null : new ArrayList<>(stack.subList(0, stack.size() - 1));
            super.visitTableSwitchInsn(min, max, defaultLabel, labels);
            branch(defaultLabel, values);
            for (Label label : labels) branch(label, values);
        }

        @Override
        public void visitLookupSwitchInsn(Label defaultLabel, int[] keys, Label[] labels) {
            List<Object> values = stack == null ? null : new ArrayList<>(stack.subList(0, stack.size() - 1));
            super.visitLookupSwitchInsn(defaultLabel, keys, labels);
            branch(defaultLabel, values);
            for (Label label : labels) branch(label, values);
        }

        @Override
        public void visitLabel(Label label) {
            super.visitLabel(label);
            stack = merge(stack, branches.get(label));
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] values) {
            List<Object> provenance = stack == null ? null : new ArrayList<>(stack);
            super.visitFrame(type, numLocal, local, numStack, values);
            // Frames describe JVM types, so retain callback tokens from incoming expression stacks.
            stack = merge(stack, provenance);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            if (bootstrap.getOwner().equals("java/lang/invoke/LambdaMetafactory")) {
                descriptor = descriptor.substring(0, descriptor.indexOf(')') + 1) + "L" + TOKEN + instruction + ";";
            }
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
        }

        @Override
        public void visitVarInsn(int opcode, int variable) {
            super.visitVarInsn(opcode, variable);
            if (opcode == Opcodes.ASTORE && locals != null && locals.get(variable) instanceof String value
                    && value.startsWith(TOKEN)) locals.set(variable, "java/lang/Object");
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            String reason = targets.get(new Site(method, instruction));
            if (reason != null && stack != null) {
                int slot = stack.size();
                Type[] arguments = Type.getArgumentTypes(descriptor);
                for (int i = arguments.length - 1; i >= 0; i--) {
                    slot -= arguments[i].getSize();
                    if (callback(stack.get(slot))) {
                        for (String value : stack.get(slot).toString().split(",")) {
                            result.put(new Site(method, Integer.parseInt(value.substring(TOKEN.length()))), reason);
                        }
                    }
                }
            }
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
        }
    }

    private static String binary(String name) { return name.replace('/', '.'); }
    private static String member(Method method) {
        return binary(method.owner()) + "#" + method.name() + method.descriptor();
    }
}
