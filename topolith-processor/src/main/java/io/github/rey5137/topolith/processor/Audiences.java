package io.github.rey5137.topolith.processor;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import javax.annotation.processing.Messager;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic.Kind;

import io.github.rey5137.topolith.contract.Audience;

/** Reads audience names from module controllers without a dependency on Spring. */
final class Audiences {
    private static final String CONTROLLER = "org.springframework.stereotype.Controller";
    private static final String REQUEST_MAPPING = "org.springframework.web.bind.annotation.RequestMapping";
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    private final Elements elements;
    private final Types types;

    Audiences(Elements elements, Types types) {
        this.elements = elements;
        this.types = types;
    }

    boolean validNames(String root, List<TypeElement> compiled, Set<String> packageInfos, Messager messager) {
        boolean valid = true;
        Set<String> packages = new TreeSet<>(packageInfos);
        for (TypeElement type : compiled) {
            String pkg = elements.getPackageOf(type).getQualifiedName().toString();
            if (!inRoot(pkg, root)) {
                continue;
            }
            packages.add(pkg);
            valid &= validNames(type, messager);
            for (ExecutableElement method : ElementFilter.methodsIn(type.getEnclosedElements())) {
                valid &= validNames(method, messager);
            }
        }
        for (String pkg : packages) {
            if (inRoot(pkg, root) && elements.getPackageElement(pkg) != null) {
                valid &= validNames(elements.getPackageElement(pkg), messager);
            }
        }
        return valid;
    }

    private boolean validNames(Element element, Messager messager) {
        Audience audience = element.getAnnotation(Audience.class);
        boolean valid = true;
        if (audience != null) {
            for (String name : audience.value()) {
                if (name.length() > 63 || !NAME.matcher(name).matches()) {
                    messager.printMessage(Kind.ERROR, "TL0050: invalid @Audience name '" + name + "'.", element);
                    valid = false;
                }
            }
        }
        return valid;
    }

    private boolean inRoot(String pkg, String root) {
        return pkg.equals(root) || pkg.startsWith(root + ".");
    }

    Set<String> names(String root, List<TypeElement> compiled) {
        Set<String> names = new TreeSet<>();
        for (TypeElement type : compiled) {
            String pkg = elements.getPackageOf(type).getQualifiedName().toString();
            if (!Contracts.isConcrete(type) || !inRoot(pkg, root)
                    || !controller(type, new HashSet<>())) {
                continue;
            }
            for (ExecutableElement method : ElementFilter.methodsIn(elements.getAllMembers(type))) {
                if (mapped(method, type, type, new HashSet<>())) {
                    Audience audience = method.getAnnotation(Audience.class);
                    if (audience == null) {
                        audience = methodAudience(method, type, type, new HashSet<>());
                    }
                    if (audience == null) {
                        audience = type.getAnnotation(Audience.class);
                    }
                    if (audience == null) {
                        audience = elements.getPackageOf(type).getAnnotation(Audience.class);
                    }
                    if (audience != null) {
                        names.addAll(Arrays.asList(audience.value()));
                    }
                }
            }
        }
        return names;
    }

    private Audience methodAudience(ExecutableElement method, TypeElement controller, TypeElement current,
            Set<String> seen) {
        if (!seen.add(current.getQualifiedName().toString())) {
            return null;
        }
        for (ExecutableElement candidate : ElementFilter.methodsIn(current.getEnclosedElements())) {
            if (candidate.equals(method) || elements.overrides(method, candidate, controller)) {
                Audience own = candidate.getAnnotation(Audience.class);
                if (own != null) {
                    return own;
                }
            }
        }
        List<? extends TypeMirror> parents = types.directSupertypes(current.asType());
        for (TypeMirror parent : parents.stream().sorted((a, b) -> Boolean.compare(
                !types.asElement(a).getKind().isInterface(), !types.asElement(b).getKind().isInterface())).toList()) {
            if (types.asElement(parent) instanceof TypeElement supertype) {
                Audience inherited = methodAudience(method, controller, supertype, seen);
                if (inherited != null) {
                    return inherited;
                }
            }
        }
        return null;
    }

    private boolean controller(TypeElement type, Set<String> seen) {
        if (!seen.add(type.getQualifiedName().toString())) {
            return false;
        }
        if (annotated(type, CONTROLLER, new HashSet<>())) {
            return true;
        }
        for (TypeMirror parent : types.directSupertypes(type.asType())) {
            if (types.asElement(parent) instanceof TypeElement supertype && controller(supertype, seen)) {
                return true;
            }
        }
        return false;
    }

    private boolean mapped(ExecutableElement method, TypeElement controller, TypeElement current, Set<String> seen) {
        if (!seen.add(current.getQualifiedName().toString())) {
            return false;
        }
        if (annotated(method, REQUEST_MAPPING, new HashSet<>())) {
            return true;
        }
        for (TypeMirror parent : types.directSupertypes(current.asType())) {
            if (types.asElement(parent) instanceof TypeElement supertype) {
                for (ExecutableElement candidate : ElementFilter.methodsIn(supertype.getEnclosedElements())) {
                    if (elements.overrides(method, candidate, controller)
                            && annotated(candidate, REQUEST_MAPPING, new HashSet<>())) {
                        return true;
                    }
                }
                if (mapped(method, controller, supertype, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean annotated(Element element, String target, Set<String> seen) {
        for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
            Element annotation = mirror.getAnnotationType().asElement();
            if (annotation.getKind() != ElementKind.ANNOTATION_TYPE || !(annotation instanceof TypeElement type)) {
                continue;
            }
            String name = type.getQualifiedName().toString();
            if (name.equals(target) || seen.add(name) && annotated(type, target, seen)) {
                return true;
            }
        }
        return false;
    }
}
