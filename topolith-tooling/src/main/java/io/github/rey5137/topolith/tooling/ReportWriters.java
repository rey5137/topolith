package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.core.Incubating;

/** Deterministic report-version 1 renderings (R-REP-01, D-223); the caller chooses where to write them. */
@Incubating
public final class ReportWriters {
    private ReportWriters() { }

    public static String markdown(ExtractionReport report) {
        var inputs = report.inputs();
        StringBuilder out = new StringBuilder("# Extraction report\n\nreport-version: 1\n\n");
        out.append("| Input | Value |\n| --- | --- |\n");
        row(out, "module-id", report.moduleId());
        row(out, "modules", Integer.toString(inputs.modules()));
        row(out, "apis", Integer.toString(inputs.apis()));
        row(out, "baselines", Integer.toString(inputs.baselines()));
        row(out, "migrations", Integer.toString(inputs.migrations()));
        row(out, "classes", Integer.toString(inputs.classes()));
        row(out, "skipped-classes", Integer.toString(inputs.skippedClasses()));
        row(out, "recorded-files", Integer.toString(inputs.recordedFiles()));
        row(out, "recorded-tests", Integer.toString(inputs.recordedTests()));
        for (String name : inputs.unreadable()) row(out, "unreadable", name);
        if (!"not-requested".equals(report.recording().coverage())) {
            out.append("\n## Recording\n\n| Field | Value |\n| --- | --- |\n");
            flatten(out, "", recording(report));
        }
        out.append("\n## Findings\n\n");
        if (report.findings().isEmpty()) out.append("No findings.\n");
        ExtractionReport.Severity severity = null;
        for (var finding : report.findings()) {
            if (severity != finding.severity()) {
                severity = finding.severity();
                out.append("\n### ").append(severity).append("\n\n");
            }
            out.append("#### ").append(finding.kind()).append("\n\n| Field | Value |\n| --- | --- |\n");
            row(out, "severity", finding.severity().name());
            finding.evidence().forEach((key, value) -> row(out, "evidence." + key, value));
            for (String name : finding.classes()) row(out, "class", name);
            for (String member : finding.members()) row(out, "member", member);
            row(out, "message", finding.message());
            row(out, "fix", finding.fix());
            out.append('\n');
        }
        out.append("\n## Not visible to bytecode\n\n");
        for (String limit : report.notVisible()) out.append("- ").append(markdownText(limit)).append('\n');
        return out.toString();
    }

    private static void row(StringBuilder out, String key, String value) {
        out.append("| ").append(key).append(" | ").append(markdownText(value)).append(" |\n");
    }

    private static String markdownText(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) out.append(c).append(value.charAt(++i));
            else if (c == '\n') out.append("<br>");
            else if (c == '&') out.append("&amp;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else if (c < 32 || Character.isSurrogate(c)) out.append("&#").append((int) c).append(';');
            else if ("\\`*_{}[]()#+-.!|~".indexOf(c) >= 0) out.append('\\').append(c);
            else out.append(c);
        }
        return out.toString();
    }

    public static String json(ExtractionReport report) {
        var inputs = report.inputs();
        StringBuilder out = new StringBuilder("{\n  \"report-version\": 1,\n  \"module-id\": ");
        out.append(jsonString(report.moduleId()));
        out.append(",\n  \"inputs\": {\n    \"modules\": ").append(inputs.modules());
        out.append(",\n    \"apis\": ").append(inputs.apis());
        out.append(",\n    \"baselines\": ").append(inputs.baselines());
        out.append(",\n    \"migrations\": ").append(inputs.migrations());
        out.append(",\n    \"classes\": ").append(inputs.classes());
        out.append(",\n    \"skipped-classes\": ").append(inputs.skippedClasses());
        out.append(",\n    \"unreadable\": ").append(jsonStrings(inputs.unreadable()));
        out.append(",\n    \"recorded-files\": ").append(inputs.recordedFiles());
        out.append(",\n    \"recorded-tests\": ").append(inputs.recordedTests());
        out.append("\n  },\n  \"findings\": [");
        for (int i = 0; i < report.findings().size(); i++) {
            if (i > 0) out.append(", ");
            var finding = report.findings().get(i);
            out.append("{\"kind\": ").append(jsonString(finding.kind().name()));
            out.append(", \"severity\": ").append(jsonString(finding.severity().name()));
            out.append(", \"evidence\": {");
            int entry = 0;
            for (var role : finding.evidence().entrySet()) {
                if (entry++ > 0) out.append(", ");
                out.append(jsonString(role.getKey())).append(": ").append(jsonString(role.getValue()));
            }
            out.append('}');
            out.append(", \"classes\": ").append(jsonStrings(finding.classes()));
            out.append(", \"members\": ").append(jsonStrings(finding.members()));
            out.append(", \"message\": ").append(jsonString(finding.message()));
            out.append(", \"fix\": ").append(jsonString(finding.fix())).append('}');
        }
        out.append("],\n  \"not-visible\": ").append(jsonStrings(report.notVisible()));
        if (!"not-requested".equals(report.recording().coverage())) {
            out.append(",\n  \"recording\": ").append(jsonValue(recording(report)));
        }
        return out.append("\n}\n").toString();
    }

    private static java.util.Map<String, Object> recording(ExtractionReport report) {
        var source = report.recording();
        var values = new java.util.LinkedHashMap<String, Object>();
        values.put("format-version", source.formatVersion());
        values.put("run-id", source.runId());
        values.put("coverage", source.coverage());
        values.put("coverage-scope", source.coverageScope());
        values.put("status", source.status());
        values.put("policy", source.policy());
        values.put("contexts", source.contexts());
        values.put("audit", source.audit());
        return values;
    }

    private static void flatten(StringBuilder out, String prefix, Object value) {
        if (value instanceof java.util.Map<?, ?> map) {
            for (var entry : ordered(map)) {
                flatten(out, prefix.isEmpty() ? entry.getKey().toString() : prefix + "." + entry.getKey(),
                        entry.getValue());
            }
        } else if (value instanceof java.util.List<?> list) {
            if (list.isEmpty()) row(out, prefix, "[]");
            for (int i = 0; i < list.size(); i++) flatten(out, prefix + "[" + i + "]", list.get(i));
        } else {
            row(out, prefix, value == null ? "unknown" : value.toString());
        }
    }

    private static String jsonValue(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) return jsonString(text);
        if (value instanceof java.util.Map<?, ?> map) {
            return ordered(map).stream().map(entry -> jsonString(entry.getKey().toString()) + ": "
                    + jsonValue(entry.getValue())).collect(java.util.stream.Collectors.joining(", ", "{", "}"));
        }
        if (value instanceof java.util.List<?> list) {
            return list.stream().map(ReportWriters::jsonValue)
                    .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
        }
        return value.toString();
    }

    private static java.util.List<? extends java.util.Map.Entry<?, ?>> ordered(java.util.Map<?, ?> map) {
        if (map instanceof java.util.LinkedHashMap<?, ?>) return java.util.List.copyOf(map.entrySet());
        return map.entrySet().stream().sorted(java.util.Comparator.comparing(entry -> entry.getKey().toString()))
                .toList();
    }

    private static String jsonStrings(java.util.List<String> values) {
        return values.stream().map(ReportWriters::jsonString)
                .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
    }

    private static String jsonString(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 32 || Character.isSurrogate(c)) {
                        out.append("\\u");
                        String hex = Integer.toHexString(c);
                        out.append("0".repeat(4 - hex.length())).append(hex);
                    } else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
