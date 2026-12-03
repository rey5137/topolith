package io.github.rey5137.topolith.processor;

import java.io.IOException;
import java.net.JarURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.tools.StandardLocation;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;

/** Event metadata is read by annotation name so the processor needs no Spring dependency. */
final class Events {
    private static final String MARKER = "io.github.rey5137.topolith.annotation.TopolithEvent";
    private static final String PAYLOAD = "org.springframework.context.PayloadApplicationEvent";
    private static final String ALIAS = "org.springframework.core.annotation.AliasFor";
    private static final Set<String> LISTENERS = Set.of("org.springframework.context.event.EventListener",
            "org.springframework.transaction.event.TransactionalEventListener",
            "org.springframework.modulith.events.ApplicationModuleListener");
    private final ProcessingEnvironment env;

    Events(ProcessingEnvironment env) { this.env = env; }

    record Metadata(Set<String> publishes, Set<String> listens) { }
    private record Attribute(String annotation, String name) { }

    Metadata read(String id, String root, Set<String> api, Set<String> dependencies,
            List<TypeElement> compiled, List<Diagnostic> problems) {
        Set<String> publishes = new TreeSet<>();
        Set<String> listens = new TreeSet<>();
        List<TypeElement> types = new ArrayList<>(compiled);
        for (String name : api) {
            var pkg = env.getElementUtils().getPackageElement(name);
            if (pkg != null) { collect(pkg, types); }
        }
        for (TypeElement type : new HashSet<>(types)) {
            if (!marked(type)) { continue; }
            String pkg = env.getElementUtils().getPackageOf(type).getQualifiedName().toString();
            String kind = api.contains(pkg) || compiled.contains(type) ? disallowedKind(type) : null;
            if (kind != null) {
                problems.add(new Diagnostic(TopolithCode.TL0068, "Event '" + binary(type) + "' in module '" + id
                        + "' is " + kind + ".", "Mark only a record or a final, concrete top-level or static nested"
                        + " class with @TopolithEvent: events are routed by exact class (D-204)."));
            }
            if (api.contains(pkg)) {
                if (kind == null) { publishes.add(binary(type)); }
            } else if (compiled.contains(type)) {
                problems.add(new Diagnostic(TopolithCode.TL0068, "Event '" + binary(type) + "' in module '" + id
                        + "' is outside its api packages " + api + ".", "Move @TopolithEvent to an api package."));
            }
        }
        for (TypeElement type : compiled) {
            String pkg = env.getElementUtils().getPackageOf(type).getQualifiedName().toString();
            if (!(pkg.equals(root) || pkg.startsWith(root + ".")) || api.contains(pkg)) { continue; }
            for (var method : ElementFilter.methodsIn(env.getElementUtils().getAllMembers(type))) {
                Set<TypeElement> events = new HashSet<>();
                boolean listener = false;
                for (AnnotationMirror annotation : method.getAnnotationMirrors()) {
                    listener |= listener(annotation, Map.of(), new HashSet<>(), events);
                }
                if (!listener) { continue; }
                var member = (ExecutableType) env.getTypeUtils().asMemberOf((DeclaredType) type.asType(), method);
                member.getParameterTypes().forEach(parameter -> add(parameter, events));
                for (TypeElement event : events) {
                    if (!marked(event) || publishes.contains(binary(event))) { continue; }
                    String publisher = publisher(event);
                    listens.add(binary(event));
                    if (publisher == null || !dependencies.contains(publisher)) {
                        problems.add(new Diagnostic(TopolithCode.TL0069, "Listener '" + binary(type) + "#"
                                + method.getSimpleName() + "' in module '" + id + "' accepts event '" + binary(event)
                                + "' from publisher '" + (publisher == null ? "unknown" : publisher)
                                + "' without a declared dependency.",
                                "Add the publisher to requires or optional and include its API descriptor."));
                    }
                }
            }
        }
        return new Metadata(publishes, listens);
    }

    private void collect(Element element, List<TypeElement> types) {
        for (TypeElement type : ElementFilter.typesIn(element.getEnclosedElements())) {
            types.add(type);
            collect(type, types);
        }
    }

    /** Why a marked type cannot carry the marker (D-204), or null for a record or a final, concrete class. */
    private static String disallowedKind(TypeElement type) {
        boolean inner = type.getNestingKind() == NestingKind.MEMBER && !type.getModifiers().contains(Modifier.STATIC);
        return switch (type.getKind()) {
            case RECORD -> inner ? "an inner class" : null;
            case CLASS -> type.getModifiers().contains(Modifier.ABSTRACT) ? "an abstract class"
                    : !type.getModifiers().contains(Modifier.FINAL) ? "a non-final class"
                    : inner ? "an inner class" : null;
            case INTERFACE -> "an interface";
            case ANNOTATION_TYPE -> "an annotation";
            case ENUM -> "an enum";
            default -> "not a record or a final class";
        };
    }

    private boolean marked(TypeElement type) {
        return type.getAnnotationMirrors().stream().anyMatch(a -> a.getAnnotationType().toString().equals(MARKER));
    }

    private boolean listener(AnnotationMirror annotation, Map<Attribute, AnnotationValue> overrides,
            Set<String> seen, Set<TypeElement> events) {
        String name = annotation.getAnnotationType().toString();
        if (!seen.add(name)) { return false; }
        Map<String, AnnotationValue> values = new HashMap<>();
        Map<String, Attribute> aliases = new HashMap<>();
        Set<String> supplied = new HashSet<>();
        env.getElementUtils().getElementValuesWithDefaults(annotation).forEach((key, value) -> {
            String attribute = key.getSimpleName().toString();
            Attribute target = new Attribute(name, attribute);
            values.put(attribute, overrides.getOrDefault(target, value));
            if (overrides.containsKey(target) || key.getDefaultValue() == null
                    || !value.toString().equals(key.getDefaultValue().toString())) { supplied.add(attribute); }
            Attribute alias = alias(key, name);
            if (alias != null) { aliases.put(attribute, alias); }
        });
        // Resolve local aliases before forwarding attributes through composed annotation levels.
        for (int pass = 0; pass < values.size(); pass++) {
            aliases.forEach((source, target) -> {
                if (target.annotation().equals(name) && supplied.contains(source) && supplied.add(target.name())) {
                    values.put(target.name(), values.get(source));
                }
            });
        }
        Map<Attribute, AnnotationValue> nested = new HashMap<>(overrides);
        aliases.forEach((source, target) -> {
            AnnotationValue value = values.get(source);
            if (!target.annotation().equals(name) && (supplied.contains(source)
                    || value.getValue() instanceof List<?> list && !list.isEmpty())) {
                nested.putIfAbsent(target, value);
            }
        });
        boolean found = LISTENERS.contains(name);
        if (found) {
            for (String attribute : List.of("value", "classes")) {
                AnnotationValue value = values.get(attribute);
                if (value == null || !(value.getValue() instanceof List<?> list)) { continue; }
                for (Object item : list) {
                    if (((AnnotationValue) item).getValue() instanceof TypeMirror mirror) { add(mirror, events); }
                }
            }
        }
        for (AnnotationMirror parent : annotation.getAnnotationType().asElement().getAnnotationMirrors()) {
            found |= listener(parent, nested, new HashSet<>(seen), events);
        }
        return found;
    }

    private Attribute alias(Element attribute, String owner) {
        for (AnnotationMirror annotation : attribute.getAnnotationMirrors()) {
            if (!annotation.getAnnotationType().toString().equals(ALIAS)) { continue; }
            String target = owner;
            String name = attribute.getSimpleName().toString();
            for (var entry : env.getElementUtils().getElementValuesWithDefaults(annotation).entrySet()) {
                String key = entry.getKey().getSimpleName().toString();
                String value = entry.getValue().getValue().toString();
                if (key.equals("annotation") && !value.equals("java.lang.annotation.Annotation")) { target = value; }
                if ((key.equals("attribute") || key.equals("value")) && !value.isEmpty()) { name = value; }
            }
            return new Attribute(target, name);
        }
        return null;
    }

    private void add(TypeMirror mirror, Set<TypeElement> events) {
        TypeMirror payload = payload(mirror);
        if (payload != null) { mirror = payload; }
        if (mirror instanceof WildcardType wildcard) {
            mirror = wildcard.getExtendsBound() != null ? wildcard.getExtendsBound() : wildcard.getSuperBound();
        }
        if (mirror instanceof DeclaredType declared && declared.asElement() instanceof TypeElement type) {
            events.add(type);
        }
    }

    private TypeMirror payload(TypeMirror mirror) {
        if (!(mirror instanceof DeclaredType declared)) { return null; }
        if (declared.asElement().toString().equals(PAYLOAD)) {
            return declared.getTypeArguments().isEmpty() ? null : declared.getTypeArguments().getFirst();
        }
        for (TypeMirror parent : env.getTypeUtils().directSupertypes(mirror)) {
            TypeMirror payload = payload(parent);
            if (payload != null) { return payload; }
        }
        return null;
    }

    private String binary(TypeElement type) { return env.getElementUtils().getBinaryName(type).toString(); }

    /** Inspect only the artifact containing this known event, including an API declaration in another package. */
    private String publisher(TypeElement event) {
        try {
            String resource = binary(event).replace('.', '/') + ".class";
            var location = env.getFiler().getResource(StandardLocation.CLASS_PATH, "", resource).toUri();
            if (location.getScheme().equals("jar")) {
                var connection = (JarURLConnection) location.toURL().openConnection();
                connection.setUseCaches(false);
                try (JarFile jar = connection.getJarFile()) {
                    for (var entry : jar.stream().filter(e -> e.getName().startsWith("META-INF/topolith/apis/")
                            && e.getName().endsWith(".properties")).toList()) {
                        try (var in = jar.getInputStream(entry)) {
                            var api = Descriptors.parseApi(entry.getName(), in);
                            if (api.publishes().contains(binary(event))) { return api.id(); }
                        }
                    }
                }
            } else if (location.getScheme().equals("file")) {
                Path base = Path.of(location);
                for (String ignored : resource.split("/")) { base = base.getParent(); }
                Path apis = base.resolve("META-INF/topolith/apis");
                if (Files.isDirectory(apis)) {
                    try (var paths = Files.list(apis)) {
                        for (Path path : paths.filter(p -> p.toString().endsWith(".properties")).sorted().toList()) {
                            try (var in = Files.newInputStream(path)) {
                                var api = Descriptors.parseApi(path.toString(), in);
                                if (api.publishes().contains(binary(event))) { return api.id(); }
                            }
                        }
                    }
                }
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Missing or malformed API metadata is reported by TL0069 at the listener.
        }
        return null;
    }
}
