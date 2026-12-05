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
        return out.append("],\n  \"not-visible\": ").append(jsonStrings(report.notVisible()))
                .append("\n}\n").toString();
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
