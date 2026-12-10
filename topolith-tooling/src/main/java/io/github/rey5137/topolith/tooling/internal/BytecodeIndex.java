package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.tooling.AdoptionReport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.TreeSet;
import java.util.jar.JarFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** Reads metadata and symbolic references without loading application classes. */
@Incubating
public final class BytecodeIndex {
    public static final String MODULE = "Lio/github/rey5137/topolith/annotation/TopolithModule;";
    static final String AUDIENCE = "Lio/github/rey5137/topolith/contract/Audience;";
    private static final String CONSUMER = "Lio/github/rey5137/topolith/contract/ConsumerImplemented;";
    private static final String CONTROLLER = "Lorg/springframework/stereotype/Controller;";
    private static final String REST_CONTROLLER = "Lorg/springframework/web/bind/annotation/RestController;";
    static final String ALIAS_FOR = "Lorg/springframework/core/annotation/AliasFor;";
    private static final String MAPPING = "Lorg/springframework/web/bind/annotation/RequestMapping;";
    final Map<String, ClassNode> local = new HashMap<>();
    private final Map<String, Set<String>> references = new HashMap<>();
    private final Map<String, ClassNode> cache = new HashMap<>();
    private final List<Path> classpath;
    private final Map<Path, Map<String, ClassNode>> jars = new HashMap<>();

    private boolean modelInput;
    private CallSiteIndex unreadable;
    private final Set<String> unreadableNames = new TreeSet<>();
    private final Map<String, ClassPathModel.CompiledClass> compiled = new HashMap<>();

    public BytecodeIndex(ClassPathModel model, CallSiteIndex calls) throws IOException {
        this(model);
        unreadable = calls;
        for (var type : calls.classes()) {
            ClassNode node = get(type.name());
            if (node != null) local.put(node.name, node);
        }
    }

    /** Indexes class metadata on demand without parsing method bodies. */
    public BytecodeIndex(ClassPathModel model) {
        classpath = List.of();
        modelInput = true;
        for (var type : model.classes()) compiled.putIfAbsent(type.name(), type);
    }

    public List<String> unreadableClasses() {
        return List.copyOf(unreadableNames);
    }

    /** Exact class references, including signatures and instruction operands, without loading application classes. */
    public Set<String> referencedTypes(String name) throws IOException {
        var type = compiled.get(name);
        return type == null ? Set.of()
                : referencedTypes(type.bytes(), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private static Set<String> referencedTypes(byte[] bytes, int flags) {
        Set<String> names = new TreeSet<>();
        new ClassReader(bytes).accept(new ClassRemapper(new ClassNode(), new Remapper(Opcodes.ASM9) {
            @Override
            public String map(String name) {
                names.add(name);
                return name;
            }
        }), flags);
        return names;
    }

    public BytecodeIndex(Path output, List<Path> classpath) throws IOException {
        this.classpath = classpath;
        if (Files.isDirectory(output)) {
            try (var paths = Files.walk(output)) {
                for (Path path : paths.filter(p -> p.toString().endsWith(".class")).sorted().toList()) {
                    byte[] bytes = Files.readAllBytes(path);
                    ClassNode node = read(bytes);
                    local.put(node.name, node);
                    Set<String> packages = new TreeSet<>();
                    references.put(node.name, packages);
                    referencedTypes(bytes, 0).forEach(name -> packages.add(pkg(name)));
                }
            }
        }
        cache.putAll(local);
    }

    public Map<String, ClassNode> localClasses() {
        return Collections.unmodifiableMap(local);
    }

    private static ClassNode read(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
        return node;
    }

    /** One compiled class, or null (and marked unreadable) when ASM cannot read it: an unsupported or corrupt file. */
    public ClassNode read(ClassPathModel.CompiledClass type) throws IOException {
        byte[] bytes = type.bytes();
        try {
            return read(bytes);
        } catch (RuntimeException corrupt) {
            unreadableNames.add(type.name().replace('/', '.'));
            if (this.unreadable != null) this.unreadable.markUnreadable(type.name());
            return null;
        }
    }

    public ClassNode get(String name) throws IOException {
        if (cache.containsKey(name)) {
            return cache.get(name);
        }
        if (compiled.containsKey(name)) {
            ClassNode node = read(compiled.get(name));
            cache.put(name, node);
            return node;
        }
        for (Path entry : classpath) {
            if (Files.isDirectory(entry)) {
                Path file = entry.resolve(name + ".class");
                if (Files.isRegularFile(file)) {
                    ClassNode node = read(Files.readAllBytes(file));
                    cache.put(name, node);
                    return node;
                }
            } else if (Files.isRegularFile(entry)) {
                Map<String, ClassNode> classes = jars.get(entry);
                if (classes == null) {
                    classes = new HashMap<>();
                    try (JarFile jar = new JarFile(entry.toFile())) {
                        for (var file : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                            try (var in = jar.getInputStream(file)) {
                                classes.put(file.getName(), read(in.readAllBytes()));
                            }
                        }
                    }
                    jars.put(entry, classes);
                }
                ClassNode node = classes.get(name + ".class");
                if (node != null) {
                    cache.put(name, node);
                    return node;
                }
            }
        }
        if (modelInput && name.startsWith("java/")) {
            try (var input = ClassLoader.getPlatformClassLoader().getResourceAsStream(name + ".class")) {
                if (input != null) {
                    ClassNode node = read(input.readAllBytes());
                    cache.put(name, node);
                    return node;
                }
            }
        }
        cache.put(name, null);
        return null;
    }

    public Set<String> references(String root, Set<String> apiPackages) {
        Set<String> result = new TreeSet<>();
        for (ClassNode node : local.values()) {
            if (inside(node, root) || apiPackages.contains(pkg(node.name))) {
                result.addAll(references.getOrDefault(node.name, Set.of()));
            }
        }
        return result;
    }

    public static String pkg(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash).replace('/', '.');
    }

    public static boolean inside(ClassNode node, String root) {
        String owner = pkg(node.name);
        return owner.equals(root) || owner.startsWith(root + ".");
    }

    static boolean concrete(ClassNode node) {
        return (node.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT)) == 0;
    }

    List<ClassNode> hierarchy(ClassNode node) throws IOException {
        List<ClassNode> result = new ArrayList<>();
        collect(node, new HashSet<>(), result);
        return result;
    }

    private void collect(ClassNode node, Set<String> seen, List<ClassNode> result) throws IOException {
        if (node == null || !seen.add(node.name)) {
            return;
        }
        result.add(node);
        for (String parent : node.interfaces) {
            collect(get(parent), seen, result);
        }
        if (node.superName != null) {
            collect(get(node.superName), seen, result);
        }
    }

    /** Why a published class cannot be routed by exact class (D-204), or null for a record or final, concrete class. */
    public static String disallowedKind(ClassNode node) {
        if ((node.access & Opcodes.ACC_ANNOTATION) != 0) { return "an annotation"; }
        if ((node.access & Opcodes.ACC_INTERFACE) != 0) { return "an interface"; }
        if ((node.access & Opcodes.ACC_ENUM) != 0) { return "an enum"; }
        if ((node.access & Opcodes.ACC_ABSTRACT) != 0) { return "an abstract class"; }
        boolean record = "java/lang/Record".equals(node.superName);
        if (!record && (node.access & Opcodes.ACC_FINAL) == 0) { return "a non-final class"; }
        for (var inner : node.innerClasses) {
            if (inner.name.equals(node.name) && inner.outerName != null && (inner.access & Opcodes.ACC_STATIC) == 0) {
                return "an inner class";
            }
        }
        for (var inner : node.innerClasses) {
            if (inner.name.equals(node.name) && inner.outerName == null) { return "a local or anonymous class"; }
        }
        return node.outerMethod != null ? "a local or anonymous class" : null;
    }

    public Set<String> publishes(String root, Set<String> apiPackages) throws IOException {
        String marker = "Lio/github/rey5137/topolith/annotation/TopolithEvent;";
        Map<String, ClassNode> candidates = new HashMap<>(local);
        for (Path entry : classpath) {
            if (Files.isDirectory(entry)) {
                for (String pkg : apiPackages) {
                    Path directory = entry.resolve(pkg.replace('.', '/'));
                    if (!Files.isDirectory(directory)) { continue; }
                    try (var files = Files.list(directory)) {
                        for (Path file : files.filter(p -> p.toString().endsWith(".class")).sorted().toList()) {
                            ClassNode node = read(Files.readAllBytes(file));
                            candidates.putIfAbsent(node.name, node);
                        }
                    }
                }
            } else if (Files.isRegularFile(entry) && entry.toString().endsWith(".jar")) {
                try (var jar = new JarFile(entry.toFile())) {
                    for (var item : jar.stream().filter(e -> e.getName().endsWith(".class")
                            && apiPackages.contains(pkg(e.getName()))).toList()) {
                        try (var in = jar.getInputStream(item)) {
                            ClassNode node = read(in.readAllBytes());
                            candidates.putIfAbsent(node.name, node);
                        }
                    }
                }
            }
        }
        Set<String> result = new TreeSet<>();
        for (ClassNode node : candidates.values()) {
            if ((apiPackages.contains(pkg(node.name)) || inside(node, root)) && annotation(node, marker) != null) {
                result.add(node.name.replace('/', '.'));
            }
        }
        return result;
    }

    public Set<String> provides(String root, Set<String> apiPackages, Set<String> listed) throws IOException {
        Set<String> found = new TreeSet<>(listed);
        for (ClassNode node : local.values()) {
            if (node.outerClass == null && inside(node, root) && concrete(node)
                    && !apiPackages.contains(pkg(node.name))) {
                for (ClassNode parent : hierarchy(node)) {
                    if (contract(parent, apiPackages)) {
                        found.add(parent.name.replace('/', '.'));
                    }
                }
            }
        }
        Set<String> redundant = new HashSet<>();
        for (String name : found) {
            ClassNode node = get(name.replace('.', '/'));
            if (node != null) {
                for (ClassNode parent : hierarchy(node)) {
                    String binaryName = parent.name.replace('/', '.');
                    if (!name.equals(binaryName)) {
                        redundant.add(binaryName);
                    }
                }
            }
        }
        found.removeAll(redundant);
        return found;
    }

    public boolean contract(ClassNode node, Set<String> apiPackages) throws IOException {
        if (node == null || (node.access & Opcodes.ACC_INTERFACE) == 0
                || (node.access & Opcodes.ACC_ANNOTATION) != 0 || node.permittedSubclasses != null
                || !apiPackages.contains(pkg(node.name)) || annotation(node, CONSUMER) != null) {
            return false;
        }
        return accessible(node);
    }

    private boolean accessible(ClassNode node) throws IOException {
        for (var inner : node.innerClasses) {
            if (inner.name.equals(node.name) && inner.outerName != null) {
                ClassNode outer = get(inner.outerName);
                return outer != null && accessible(outer)
                        && ((inner.access & Opcodes.ACC_PUBLIC) != 0
                                || (outer.access & Opcodes.ACC_INTERFACE) != 0);
            }
        }
        return (node.access & Opcodes.ACC_PUBLIC) != 0;
    }

    record AudienceHandler(CallSiteIndex.Method method, Set<String> audiences, Set<String> paths) { }

    public Set<String> audiences(String root) throws IOException {
        Set<String> result = new TreeSet<>();
        audienceHandlers(root).forEach(handler -> result.addAll(handler.audiences()));
        return result;
    }

    List<AudienceHandler> audienceHandlers(String root) throws IOException {
        List<AudienceHandler> result = new ArrayList<>();
        for (ClassNode node : local.values()) {
            if (node.outerClass != null || !inside(node, root) || !concrete(node)) {
                continue;
            }
            List<ClassNode> parents = hierarchy(node);
            boolean controller = false;
            for (ClassNode parent : parents) {
                controller |= annotated(annotationList(parent), CONTROLLER, new HashSet<>());
            }
            if (!controller) {
                continue;
            }
            Set<String> methods = new HashSet<>();
            for (ClassNode parent : parents) {
                for (MethodNode method : parent.methods) {
                    if (method.name.startsWith("<")
                            || parent != node && (method.access & Opcodes.ACC_PRIVATE) != 0
                            || !methods.add(method.name + parameters(method))) {
                        continue;
                    }
                    boolean mapped = false;
                    Set<String> paths = null;
                    AnnotationNode audience = null;
                    for (ClassNode owner : parents) {
                        for (MethodNode candidate : owner.methods) {
                            if (candidate.name.equals(method.name)
                                    && parameters(candidate).equals(parameters(method))) {
                                List<AnnotationNode> annotations = annotations(candidate.visibleAnnotations,
                                        candidate.invisibleAnnotations);
                                Set<String> candidatePaths = mappingPaths(annotations, new HashSet<>());
                                mapped |= candidatePaths != null;
                                if (paths == null) paths = candidatePaths;
                                if (audience == null) {
                                    audience = find(annotations, AUDIENCE);
                                }
                            }
                        }
                    }
                    if (audience == null) {
                        audience = annotation(node, AUDIENCE);
                    }
                    if (audience == null) {
                        ClassNode info = get(pkg(node.name).replace('.', '/') + "/package-info");
                        audience = info == null ? null : annotation(info, AUDIENCE);
                    }
                    if (mapped) {
                        Set<String> prefixes = null;
                        for (ClassNode owner : parents) {
                            if (prefixes == null) prefixes = mappingPaths(annotationList(owner), new HashSet<>());
                        }
                        if (prefixes == null) prefixes = Set.of("");
                        Set<String> routes = new TreeSet<>();
                        for (String prefix : prefixes) {
                            for (String path : paths) {
                                if (!prefix.contains("${") && !prefix.contains("#{")
                                        && !path.contains("${") && !path.contains("#{")) {
                                    String route = prefix.isEmpty() ? path : path.isEmpty() ? prefix
                                            : prefix.replaceAll("/+$", "") + "/" + path.replaceAll("^/+", "");
                                    routes.add(route.isEmpty() || route.startsWith("/") ? route : "/" + route);
                                }
                            }
                        }
                        result.add(new AudienceHandler(new CallSiteIndex.Method(node.name, method.name, method.desc),
                                values(audience, "value"), routes));
                    }
                }
            }
        }
        return result;
    }

    AdoptionReport.Step adoptionPaths(List<String> names, String id, String api) throws IOException {
        List<AdoptionReport.Finding> findings = new ArrayList<>();
        String modulePrefix = "/" + id;
        boolean needsChange = false;
        for (String name : names) {
            ClassNode node = get(name);
            if (node == null || !concrete(node)) continue;
            var parents = hierarchy(node);
            boolean controller = false;
            boolean hasContract = false;
            Set<String> prefixes = null;
            for (ClassNode parent : parents) {
                var annotations = annotationList(parent);
                controller |= annotated(annotations, CONTROLLER, new HashSet<>())
                        || annotated(annotations, REST_CONTROLLER, new HashSet<>());
                hasContract |= contract(parent, Set.of(api));
                if (prefixes == null) prefixes = mappingPaths(annotations, new HashSet<>(), true);
            }
            if (!controller) continue;
            if (prefixes == null) prefixes = Set.of("");
            Map<String, Set<String>> mappings = new TreeMap<>();
            for (ClassNode parent : parents) {
                for (MethodNode method : parent.methods) {
                    if (method.name.startsWith("<") || (method.access & Opcodes.ACC_BRIDGE) != 0
                            || parent != node && (method.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) != 0) {
                        continue;
                    }
                    String member = method.name + parameters(method);
                    if (mappings.containsKey(member)) continue;
                    var paths = mappingPaths(annotations(method.visibleAnnotations, method.invisibleAnnotations),
                            new HashSet<>(), true);
                    if (paths != null) mappings.put(member, paths);
                }
            }
            for (var mapping : mappings.entrySet()) {
                for (String prefix : new TreeSet<>(prefixes)) {
                    String classPath = joinMapping(prefix, "");
                    boolean prefixed = classPath.equals(modulePrefix) || classPath.startsWith(modulePrefix + "/");
                    for (String path : new TreeSet<>(mapping.getValue())) {
                        String today = joinMapping(prefix, path);
                        String fix = prefixed ? "Remove the module prefix from the class-level mapping." : "";
                        if (!hasContract) {
                            fix = (fix + " Implement a contract in " + api + ".").strip();
                        }
                        needsChange |= prefixed || !hasContract;
                        findings.add(AdoptionChecks.finding("handler-mapping",
                                "Handler mapping " + today + " becomes " + modulePrefix + today + ".", fix,
                                "class", name.replace('/', '.'), "member", mapping.getKey(),
                                "path", today, "adopted-path", modulePrefix + today));
                    }
                }
            }
        }
        var status = findings.isEmpty() ? AdoptionReport.Status.NOT_APPLICABLE
                : needsChange ? AdoptionReport.Status.TODO : AdoptionReport.Status.DONE;
        return new AdoptionReport.Step(6, "Path prefix", status, findings);
    }

    private static String joinMapping(String prefix, String path) {
        String base = mappingSegment(prefix);
        String suffix = mappingSegment(path);
        if (suffix.isEmpty()) return base.isEmpty() ? "/" : base;
        if (base.isEmpty()) return suffix;
        if (!base.equals(suffix) && wildcardMatch(base, suffix)) return suffix;
        if (base.endsWith("/**")) return concatenateMapping(base.substring(0, base.length() - 3), suffix);
        if (base.endsWith("/*")) return concatenateMapping(base.substring(0, base.length() - 2), suffix);

        int starDot = base.lastIndexOf("*.");
        if (starDot > base.lastIndexOf('/') && base.indexOf('{') < 0) {
            int slash = suffix.lastIndexOf('/');
            String baseDirectory = base.substring(0, base.lastIndexOf('/'));
            if (wildcardMatch(baseDirectory, suffix.substring(0, slash))) {
                int dot = suffix.indexOf('.', slash + 1);
                String extension = base.substring(starDot + 1);
                if (extension.equals(".*")) return suffix;
                if (dot < 0) return suffix + extension;
                if (suffix.substring(dot).equals(".*")) return suffix.substring(0, dot) + extension;
            }
        }
        return concatenateMapping(base, suffix);
    }

    private static String mappingSegment(String segment) {
        return segment.isEmpty() || segment.startsWith("/") ? segment : "/" + segment;
    }

    private static String concatenateMapping(String base, String suffix) {
        return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + suffix;
    }

    private static boolean wildcardMatch(String pattern, String path) {
        if (pattern.indexOf('{') >= 0) return false;
        if (pattern.endsWith("/**")) {
            String directory = pattern.substring(0, pattern.length() - 3);
            if (wildcardMatch(directory, path)) return true;
            for (int slash = path.lastIndexOf('/'); slash >= 0; slash = path.lastIndexOf('/', slash - 1)) {
                if (wildcardMatch(directory, path.substring(0, slash))) return true;
            }
            return false;
        }
        if (pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0) return pattern.equals(path);
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char character = pattern.charAt(i);
            switch (character) {
                case '*' -> regex.append("[^/]*");
                case '?' -> regex.append("[^/]");
                default -> regex.append(Pattern.quote(String.valueOf(character)));
            }
        }
        return path.matches(regex.toString());
    }

    private Set<String> mappingPaths(List<AnnotationNode> annotations, Set<String> seen) throws IOException {
        return mappingPaths(annotations, seen, false);
    }

    private Set<String> mappingPaths(List<AnnotationNode> annotations, Set<String> seen, boolean adoption)
            throws IOException {
        for (AnnotationNode annotation : annotations) {
            if (annotation.desc.equals(MAPPING) || annotation.desc.matches(
                    "Lorg/springframework/web/bind/annotation/(Get|Post|Put|Delete|Patch)Mapping;")) {
                Set<String> paths = values(annotation, "path");
                if (paths.isEmpty()) paths = values(annotation, "value");
                return paths.isEmpty() ? Set.of("") : paths;
            }
            if (adoption && annotation.desc.matches(
                    "Lorg/springframework/web/service/annotation/(Http|Get|Post|Put|Delete|Patch)Exchange;")) {
                String path = value(annotation, "url");
                return Set.of(path.isEmpty() ? value(annotation, "value") : path);
            }
            if (seen.add(annotation.desc)) {
                ClassNode type = get(annotation.desc.substring(1, annotation.desc.length() - 1));
                if (type != null) {
                    Set<String> paths = mappingPaths(annotationList(type), seen, adoption);
                    if (paths != null) {
                        if (!adoption) return Set.of();
                        var aliases = mappingAliases(annotation, type);
                        return aliases.isEmpty() ? paths : aliases;
                    }
                }
            }
        }
        return null;
    }

    private Set<String> mappingAliases(AnnotationNode annotation, ClassNode type) throws IOException {
        Map<String, Object> attributes = new HashMap<>();
        if (annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                attributes.put((String) annotation.values.get(i), annotation.values.get(i + 1));
            }
        }
        Map<String, Set<String>> explicit = new TreeMap<>();
        Map<String, Set<String>> defaults = new TreeMap<>();
        for (MethodNode method : type.methods) {
            if (!method.desc.equals("()[Ljava/lang/String;") && !method.desc.equals("()Ljava/lang/String;")) continue;
            String target = mappingAliasTarget(type, method, new HashSet<>());
            if (target == null) continue;
            Object supplied = attributes.get(method.name);
            var group = supplied == null ? defaults : explicit;
            var paths = group.computeIfAbsent(target, unused -> new TreeSet<>());
            addMappingPaths(paths, supplied == null ? method.annotationDefault : supplied);
        }
        explicit.forEach(defaults::put);
        Set<String> paths = new TreeSet<>();
        defaults.values().forEach(paths::addAll);
        return paths;
    }

    private static void addMappingPaths(Set<String> paths, Object value) {
        if (value instanceof List<?> list) {
            for (Object entry : list) paths.add((String) entry);
        } else if (value instanceof String path && !path.isEmpty()) {
            paths.add(path);
        }
    }

    private String mappingAliasTarget(ClassNode type, MethodNode method, Set<Map.Entry<String, String>> seen)
            throws IOException {
        var alias = annotation(method, ALIAS_FOR);
        if (alias == null || !seen.add(Map.entry(type.name, method.name))) return null;
        String target = value(alias, "attribute");
        if (target.isEmpty()) target = value(alias, "value");
        if (target.isEmpty()) target = method.name;
        String owner = value(alias, "annotation");
        if (owner.contains("/web/bind/annotation/") || owner.contains("/web/service/annotation/")) {
            return Set.of("value", "path", "url").contains(target) ? owner : null;
        }
        if (owner.length() < 3 || owner.charAt(0) != 'L' || !owner.endsWith(";")
                || !annotated(annotationList(type), owner, new HashSet<>())) {
            return null;
        }
        ClassNode parent = get(Type.getType(owner).getInternalName());
        if (parent == null) return null;
        for (MethodNode member : parent.methods) {
            if (!member.name.equals(target)) continue;
            var mapping = mappingAliasTarget(parent, member, seen);
            if (mapping != null) return mapping;
        }
        return null;
    }

    private static String parameters(MethodNode method) {
        return method.desc.substring(0, method.desc.indexOf(')') + 1);
    }

    private boolean annotated(List<AnnotationNode> annotations, String target, Set<String> seen) throws IOException {
        for (AnnotationNode annotation : annotations) {
            if (annotation.desc.equals(target)) {
                return true;
            }
            if (seen.add(annotation.desc)) {
                ClassNode type = get(annotation.desc.substring(1, annotation.desc.length() - 1));
                if (type != null && annotated(annotationList(type), target, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static AnnotationNode annotation(ClassNode node, String descriptor) {
        return find(annotationList(node), descriptor);
    }

    static AnnotationNode annotation(MethodNode method, String descriptor) {
        return find(annotations(method.visibleAnnotations, method.invisibleAnnotations), descriptor);
    }

    static List<AnnotationNode> annotationList(ClassNode node) {
        return annotations(node.visibleAnnotations, node.invisibleAnnotations);
    }

    static List<AnnotationNode> annotations(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
        List<AnnotationNode> result = new ArrayList<>();
        if (visible != null) {
            result.addAll(visible);
        }
        if (invisible != null) {
            result.addAll(invisible);
        }
        return result;
    }

    private static AnnotationNode find(List<AnnotationNode> annotations, String descriptor) {
        return annotations.stream().filter(a -> a.desc.equals(descriptor)).findFirst().orElse(null);
    }

    public static String value(AnnotationNode annotation, String key) {
        if (annotation != null && annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (annotation.values.get(i).equals(key)) {
                    return String.valueOf(annotation.values.get(i + 1));
                }
            }
        }
        return "";
    }

    public static Set<String> values(AnnotationNode annotation, String key) {
        Set<String> result = new TreeSet<>();
        if (annotation != null && annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (annotation.values.get(i).equals(key) && annotation.values.get(i + 1) instanceof List<?> values) {
                    values.forEach(value -> result.add((String) value));
                }
            }
        }
        return result;
    }
}
