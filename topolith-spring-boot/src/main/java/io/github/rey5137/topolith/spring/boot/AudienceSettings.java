package io.github.rey5137.topolith.spring.boot;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.Topology;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;

/** Host audience keys are fixed with the topology at refresh (R-AUD-02). */
final class AudienceSettings {
    private static final String PREFIX = "topolith.audiences";
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    private AudienceSettings() {
    }

    static Map<String, String> bind(Binder binder, Topology topology, Collection<ModuleDescriptor> modules,
            List<Diagnostic> problems) {
        Set<String> declared = new TreeSet<>();
        modules.forEach(module -> declared.addAll(module.audiences()));
        TreeMap<String, String> result = new TreeMap<>();
        try {
            binder.bind(PREFIX, Bindable.mapOf(String.class, Object.class)).ifBound(audiences ->
                    audiences.forEach((name, value) -> {
                        if (!validName(name) || !declared.contains(name)) {
                            problem(problems, TopolithCode.TL0052, "invalid or undeclared audience '" + name + "'");
                        }
                        Map<?, ?> settings = value instanceof Map<?, ?> map ? map : Map.of();
                        Object pathValue = settings.get("path");
                        String path = pathValue instanceof String string ? string : "";
                        if (!validPath(path)) {
                            problem(problems, TopolithCode.TL0053, "invalid path for audience '" + name + "'");
                        } else {
                            result.put(name, path);
                        }
                        if (settings.get("modules") instanceof Map<?, ?> overrides) {
                            overrides.forEach((id, override) -> {
                                if (override instanceof Map<?, ?> values && values.containsKey("path")) {
                                    problem(problems, TopolithCode.TL0054,
                                            "reserved source path for audience '" + name + "', module '" + id + "'");
                                }
                            });
                        }
                    }));
        } catch (BindException e) {
            problem(problems, TopolithCode.TL0052, "invalid audience configuration '" + e.getName() + "'");
        }
        result.forEach((name, path) -> {
            result.tailMap(name, false).forEach((other, otherPath) -> {
                if (overlaps(path, otherPath)) {
                    problem(problems, TopolithCode.TL0053, "audience paths for '" + name + "' and '" + other
                            + "' overlap");
                }
            });
            topology.known().forEach(id -> {
                if (overlaps(path, "/" + id)) {
                    problem(problems, TopolithCode.TL0053, "audience '" + name + "' overlaps module '" + id + "'");
                }
            });
        });
        return Map.copyOf(result);
    }

    /** Whether {@code name} is a valid audience name: lower-case kebab-case, at most 63 characters. */
    static boolean validName(String name) {
        return name.length() <= 63 && NAME.matcher(name).matches();
    }

    /** Whether two prefixes are equal or nested, segment-wise; an empty one (from {@code /}) overlaps everything. */
    static boolean overlaps(String left, String right) {
        String a = stripSlash(left);
        String b = stripSlash(right);
        return a.equals(b) || a.isEmpty() || b.isEmpty() || a.startsWith(b + "/") || b.startsWith(a + "/");
    }

    /**
     * A {@code /}-prefixed path of literal segments, with any trailing slashes (TL0053 otherwise, D-167): each
     * segment non-empty, an RFC 3986 {@code pchar} run without {@code %} or {@code ;}, and not {@code .} or
     * {@code ..}, so the container cannot normalise it.
     */
    static boolean validPath(String path) {
        if (!path.startsWith("/")) {
            return false;
        }
        String rest = stripSlash(path);
        return rest.isEmpty() || Arrays.stream(rest.substring(1).split("/", -1))
                .allMatch(AudienceSettings::validSegment);
    }

    private static boolean validSegment(String segment) {
        return !segment.isEmpty() && !segment.equals(".") && !segment.equals("..")
                && segment.chars().allMatch(c -> c < 128
                        && (Character.isLetterOrDigit(c) || "-._~!$&'()+,=:@".indexOf(c) >= 0));
    }

    static String stripSlash(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(0, end);
    }

    private static void problem(List<Diagnostic> problems, TopolithCode code, String reason) {
        problems.add(new Diagnostic(code, reason + ".", "Correct " + PREFIX + " configuration."));
    }
}
