package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.core.Incubating;

/** Deterministic report-version 1 renderings; the caller chooses where to write them. */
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
        out.append("\n## Findings\n\n");
        if (report.findings().isEmpty()) out.append("No findings.\n");
        for (String finding : report.findings()) out.append("- ").append(markdownText(finding)).append('\n');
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
        out.append("\n  },\n  \"findings\": [");
        for (int i = 0; i < report.findings().size(); i++) {
            if (i > 0) out.append(", ");
            out.append(jsonString(report.findings().get(i)));
        }
        return out.append("]\n}\n").toString();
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
