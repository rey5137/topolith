package io.github.rey5137.topolith.tooling;

import java.util.ArrayList;

import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExtractionReportWritersTest {
    @Test
    void ac_rep_34_static_reports_emit_not_requested_in_both_formats() {
        var report = new ExtractionReport("payment", new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0,
                List.of(), 0, 0), List.of());
        var json = parseJson(ReportWriters.json(report));
        var recording = (Map<?, ?>) json.get("recording");
        assertNotNull(recording);
        assertEquals(List.of("format-version", "run-id", "coverage", "coverage-scope", "status", "policy",
                "contexts", "audit"), new ArrayList<>(recording.keySet()));
        assertNull(recording.get("format-version"));
        assertNull(recording.get("run-id"));
        assertEquals("not-requested", recording.get("coverage"));
        assertEquals("unknown", recording.get("coverage-scope"));
        assertEquals("unknown", recording.get("status"));
        assertEquals("unknown", recording.get("policy"));
        assertEquals(List.of(), recording.get("contexts"));
        assertNull(recording.get("audit"));
        assertEquals(List.of(), json.get("findings"));
        assertEquals(1, json.get("report-version"));
        String markdown = ReportWriters.markdown(report);
        for (String row : List.of("format-version | unknown", "run-id | unknown", "coverage | not\\-requested",
                "coverage-scope | unknown", "status | unknown", "policy | unknown", "contexts | \\[\\]",
                "audit | unknown")) {
            assertTrue(markdown.contains("| " + row + " |"), row);
        }
    }

    @Test
    void ac_rep_34_recording_details_match_across_formats() {
        var context = Map.<String, Object>of("id", "ctx", "policy", "exclusive-context",
                "capabilities", Map.of("http", true));
        var reason = Map.<String, Object>of("category", "fixture", "code", "class-fixture", "count", 2);
        var audit = Map.<String, Object>of("fixture", 2, "reasons", List.of(reason));
        var recording = new ExtractionReport.Recording(2, "run", "verified", "launcher-session", "complete",
                "exclusive-context", List.of(context), audit);
        var report = new ExtractionReport("payment", new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0,
                List.of(), 1, 1), List.of(), recording);
        String markdown = ReportWriters.markdown(report);
        var json = parseJson(ReportWriters.json(report));
        var recorded = (Map<?, ?>) json.get("recording");
        assertEquals("verified", recorded.get("coverage"));
        assertEquals("complete", recorded.get("status"));
        assertEquals("exclusive-context", recorded.get("policy"));
        assertEquals(List.of(context), recorded.get("contexts"));
        assertEquals(audit, recorded.get("audit"));
        for (String value : List.of("verified", "complete", "exclusive\\-context", "launcher\\-session",
                "contexts[0].capabilities.http", "audit.fixture", "class\\-fixture")) {
            assertTrue(markdown.contains(value), value);
        }
        assertTrue(markdown.contains("independent execution inventory"));
        assertTrue(markdown.contains("not causal attribution"));
        var legacy = new ExtractionReport("payment", report.inputs(), List.of(),
                new ExtractionReport.Recording(1, null, "unknown", "unknown", "unknown", "unknown",
                        List.of(), null));
        assertTrue(ReportWriters.markdown(legacy).contains("| coverage | unknown |"));
        assertEquals("unknown", ((Map<?, ?>) parseJson(ReportWriters.json(legacy)).get("recording")).get("coverage"));
    }

    @Test
    void ac_rep_02_markdown_and_json_have_equivalent_content_and_stable_order() {
        for (List<Finding> findings : List.of(List.<Finding>of(), List.of(
                new Finding(Kind.SHARED_TABLE, Severity.INFO, Map.of(), List.of(), List.of(), "info", "inspect"),
                new Finding(Kind.PROHIBITED_TYPE, Severity.BLOCKER, evidence("contract", "b", "type", "a",
                        "member", "z"), List.of("b", "a"), List.of("z", "m"), "first finding", "replace type"),
                new Finding(Kind.FROZEN_NON_API_REFERENCE, Severity.BLOCKER, evidence("from", "c", "to", "d"),
                        List.of("c"), List.of(), "second finding", "use API"),
                new Finding(Kind.SHARED_TABLE, Severity.COST, Map.of(), List.of(), List.of(), "cost", "inspect")))) {
            ExtractionReport report = new ExtractionReport("payment",
                    new ExtractionReport.InputsSummary(2, 3, 4, 5, 6, 1,
                            List.of("db/shared/a-b.xml", "example.Future")), findings);
            String json = ReportWriters.json(report);
            String markdown = ReportWriters.markdown(report);
            Map<String, Object> parsedJson = parseJson(json);
            Map<String, Object> parsedMarkdown = parseMarkdown(markdown);
            parsedJson.remove("recording");
            assertEquals(Map.of("report-version", 1, "module-id", "payment",
                    "inputs", Map.of("modules", 2, "apis", 3, "baselines", 4, "migrations", 5,
                            "classes", 6, "skipped-classes", 1,
                            "unreadable", List.of("db/shared/a-b.xml", "example.Future"),
                            "recorded-files", 0, "recorded-tests", 0),
                    "not-visible", report.notVisible(),
                    "findings", report.findings().stream()
                            .map(ExtractionReportWritersTest::fields).toList()), parsedJson);
            assertEquals(parsedJson, parsedMarkdown);
            assertEquals(json, ReportWriters.json(report));
            assertEquals(markdown, ReportWriters.markdown(report));
            assertTrue(json.indexOf("\"modules\"") < json.indexOf("\"classes\""));
            assertTrue(markdown.indexOf("| modules |") < markdown.indexOf("| classes |"));
        }
    }

    @Test
    void ac_rep_02_strings_round_trip_quotes_controls_unicode_and_markdown_syntax() {
        String value = "\"\\\b\f\n\r\t\u0000\u001f / café \ud83d\ude80 \ud800 &<> |*_`[]()#!-~";
        ExtractionReport report = new ExtractionReport(value,
                new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0, List.of()), List.of(
                        new Finding(Kind.SHARED_TABLE, Severity.BLOCKER, evidence("table", value, "migration", ""),
                                List.of(value, ""), List.of(value), value, "")));
        Map<String, Object> json = parseJson(ReportWriters.json(report));
        assertEquals(value, json.get("module-id"));
        assertEquals(report.findings().stream().map(ExtractionReportWritersTest::fields).toList(),
                json.get("findings"));
        json.remove("recording");
        assertEquals(json, parseMarkdown(ReportWriters.markdown(report)));
        assertTrue(ReportWriters.json(report).contains("\\u0000\\u001f"));
        assertTrue(ReportWriters.markdown(report).contains("&amp;&lt;&gt;"));
    }

    @Test
    void ac_rep_02_findings_keep_analysis_order_evidence_and_sort_by_severity_kind_lists_and_evidence() {
        Map<String, String> roles = evidence("to", "z", "from", "a");
        List<String> classes = new ArrayList<>(List.of("b", "a"));
        List<String> members = new ArrayList<>(List.of("z", "m"));
        Finding first = new Finding(Kind.PROHIBITED_TYPE, Severity.BLOCKER, roles, classes, members, "message",
                "fix");
        roles.clear();
        classes.clear();
        members.clear();
        assertEquals(List.of("to", "from"), List.copyOf(first.evidence().keySet()));
        assertEquals(List.of("b", "a"), first.classes());
        assertEquals(List.of("z", "m"), first.members());
        assertThrows(UnsupportedOperationException.class, () -> first.evidence().put("k", "v"));
        assertThrows(UnsupportedOperationException.class, () -> first.classes().add("c"));
        assertThrows(UnsupportedOperationException.class, () -> first.members().add("n"));
        Finding second = new Finding(Kind.PROHIBITED_TYPE, Severity.BLOCKER, evidence("type", "b"),
                List.of("a", "b"), List.of("n"), "message", "fix");
        Finding secondByEvidence = new Finding(Kind.PROHIBITED_TYPE, Severity.BLOCKER, evidence("type", "a"),
                List.of("a", "b"), List.of("n"), "message", "fix");
        Finding third = new Finding(Kind.PROHIBITED_TYPE, Severity.BLOCKER, Map.of(),
                List.of("c"), List.of(), "message", "fix");
        Finding fourth = new Finding(Kind.SHARED_TABLE, Severity.BLOCKER, Map.of(),
                List.of(), List.of(), "message", "fix");
        Finding fifth = new Finding(Kind.FROZEN_NON_API_REFERENCE, Severity.COST, Map.of(),
                List.of(), List.of(), "message", "fix");
        List<Finding> input = new ArrayList<>(List.of(fifth, fourth, third, second, first, secondByEvidence));
        ExtractionReport report = new ExtractionReport("payment",
                new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0, List.of()), input);
        input.clear();
        assertEquals(List.of(secondByEvidence, second, first, third, fourth, fifth), report.findings());
        assertThrows(UnsupportedOperationException.class, () -> report.findings().clear());
        String markdown = ReportWriters.markdown(report);
        assertEquals(1, markdown.split("### BLOCKER\\n", -1).length - 1);
        assertTrue(markdown.indexOf("### BLOCKER") < markdown.indexOf("### COST"));
    }

    @Test
    void ac_rep_02_evidence_rejects_null_roles() {
        Map<String, String> nullKey = new LinkedHashMap<>();
        nullKey.put(null, "a");
        Map<String, String> nullValue = new LinkedHashMap<>();
        nullValue.put("from", null);
        for (Map<String, String> evidence : java.util.Arrays.asList(null, nullKey, nullValue)) {
            assertThrows(NullPointerException.class, () -> new Finding(Kind.FROZEN_NON_API_REFERENCE,
                    Severity.BLOCKER, evidence, List.of(), List.of(), "message", "fix"));
        }
    }

    @Test
    void ac_rep_02_evidence_keys_keep_insertion_order_in_json_and_markdown() {
        ExtractionReport report = new ExtractionReport("order",
                new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0, List.of()),
                List.of(new Finding(Kind.FROZEN_NON_API_REFERENCE, Severity.BLOCKER, evidence("to", "b", "from", "a"),
                        List.of("a", "b"), List.of(), "message", "fix")));
        String json = ReportWriters.json(report);
        assertTrue(json.contains("\"severity\": \"BLOCKER\", \"evidence\": {\"to\": \"b\", \"from\": \"a\"}, "
                + "\"classes\": [\"a\", \"b\"]"), json);
        assertTrue(ReportWriters.markdown(report).contains(
                "| severity | BLOCKER |\n| evidence.to | b |\n| evidence.from | a |\n| class | a |\n"));
        assertEquals(List.of("to", "from"), List.copyOf(evidence(parseJson(json), 0).keySet()));
        assertEquals(List.of("to", "from"), List.copyOf(evidence(parseMarkdown(ReportWriters.markdown(report)), 0)
                .keySet()));
    }

    /** Evidence roles from alternating key and value arguments, in argument order. */
    static Map<String, String> evidence(String... keysAndValues) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) result.put(keysAndValues[i], keysAndValues[i + 1]);
        return result;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> evidence(Map<String, Object> parsedReport, int finding) {
        var findings = (List<Map<String, Object>>) parsedReport.get("findings");
        return (Map<String, Object>) findings.get(finding).get("evidence");
    }

    @Test
    void ac_rep_16_visibility_limits_are_fixed_immutable_and_in_both_formats() {
        ExtractionReport report = new ExtractionReport("order",
                new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0, List.of()), List.of());
        List<String> limits = List.of("Reflection", "SpEL", "Spring Data derived and native queries",
                "String-built SQL", "Physical naming strategies",
                "Calls through a dependency absent from the host class path",
                "Higher-order calls outside Iterable.forEach, Map.forEach, Iterator.forEachRemaining"
                        + " and java.util.stream",
                "Recorded calls measure eligible internal observations only; skipped modes, disabled observations and "
                        + "unexecuted code are unmeasured. Absence of a finding does not prove absence of call cost.");
        assertEquals(limits, report.notVisible());
        assertThrows(UnsupportedOperationException.class, () -> report.notVisible().clear());
        assertTrue(ReportWriters.markdown(report).contains("## Not visible to bytecode\n"));
        assertEquals(limits, parseMarkdown(ReportWriters.markdown(report)).get("not-visible"));
        assertEquals(limits, parseJson(ReportWriters.json(report)).get("not-visible"));
        ExtractionReport equal = new ExtractionReport("order", report.inputs(), List.of());
        assertEquals(equal, report);
        assertEquals(equal.hashCode(), report.hashCode());
        assertEquals(java.util.Objects.hash(report.moduleId(), report.inputs(), report.findings(),
                report.recording(), limits),
                report.hashCode());
        assertEquals(1, parseJson(ReportWriters.json(report)).get("report-version"));
    }

    static Map<String, Object> fields(Finding finding) {
        return Map.of("kind", finding.kind().name(), "severity", finding.severity().name(),
                "evidence", finding.evidence(), "classes", finding.classes(), "members", finding.members(),
                "message", finding.message(), "fix", finding.fix());
    }

    /** The JSON report without its recording block, which {@link #parseMarkdown} does not read (compared on its own
     * in the recording-details tests). */
    static Map<String, Object> withoutRecording(Map<String, Object> json) {
        Map<String, Object> copy = new LinkedHashMap<>(json);
        copy.remove("recording");
        return copy;
    }

    static Map<String, Object> parseMarkdown(String text) {
        Map<String, Object> report = new LinkedHashMap<>();
        Map<String, Object> inputs = new LinkedHashMap<>();
        List<String> unreadable = new ArrayList<>();
        List<Map<String, Object>> findings = new ArrayList<>();
        Map<String, Object> finding = null;
        for (String line : text.split("\n")) {
            if (line.startsWith("report-version: ")) {
                report.put("report-version", Integer.parseInt(line.substring("report-version: ".length())));
            } else if (line.startsWith("| module-id | ")) {
                report.put("module-id", decodeMarkdown(line.substring(14, line.length() - 2)));
            } else if (line.matches("\\| (modules|apis|baselines|migrations|classes|skipped-classes"
                    + "|recorded-files|recorded-tests) \\| [0-9]+ \\|")) {
                String[] cells = line.split("\\|");
                inputs.put(cells[1].strip(), Integer.parseInt(cells[2].strip()));
                if (cells[1].strip().equals("skipped-classes")) inputs.put("unreadable", unreadable);
            } else if (line.startsWith("| unreadable | ")) {
                unreadable.add(decodeMarkdown(line.substring(15, line.length() - 2)));
            } else if (line.startsWith("#### ")) {
                finding = new LinkedHashMap<>();
                finding.put("kind", line.substring(5));
                finding.put("evidence", new LinkedHashMap<String, Object>());
                finding.put("classes", new ArrayList<String>());
                finding.put("members", new ArrayList<String>());
                findings.add(finding);
            } else if (line.matches("\\| (severity|evidence\\..*|class|member|message|fix) \\| .*")) {
                int separator = line.indexOf(" | ");
                String key = line.substring(2, separator);
                String value = decodeMarkdown(line.substring(separator + 3, line.length() - 2));
                if (key.startsWith("evidence.")) {
                    @SuppressWarnings("unchecked")
                    var roles = (Map<String, Object>) finding.get("evidence");
                    roles.put(key.substring("evidence.".length()), value);
                } else if (key.equals("class") || key.equals("member")) {
                    @SuppressWarnings("unchecked")
                    List<String> names = (List<String>) finding.get(key.equals("class") ? "classes" : "members");
                    names.add(value);
                } else finding.put(key, value);
            }
        }
        report.put("inputs", inputs);
        report.put("findings", findings);
        report.put("not-visible", text.lines().filter(line -> line.startsWith("- "))
                .map(line -> decodeMarkdown(line.substring(2))).toList());
        return report;
    }

    private static String decodeMarkdown(String value) {
        StringBuilder decoded = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') decoded.append(value.charAt(++i));
            else if (value.startsWith("<br>", i)) {
                decoded.append('\n');
                i += 3;
            } else if (c == '&') {
                int end = value.indexOf(';', i);
                String entity = value.substring(i + 1, end);
                decoded.append(switch (entity) {
                    case "amp" -> '&';
                    case "lt" -> '<';
                    case "gt" -> '>';
                    default -> (char) Integer.parseInt(entity.substring(1));
                });
                i = end;
            } else decoded.append(c);
        }
        return decoded.toString();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseJson(String text) {
        JsonReader reader = new JsonReader(text);
        Map<String, Object> result = (Map<String, Object>) reader.value();
        assertEquals(text.length(), reader.offset);
        return result;
    }

    /** Independent strict reader for the JSON values exercised here; no production JSON dependency. */
    private static final class JsonReader {
        private final String text;
        private int offset;

        private JsonReader(String text) {
            this.text = text;
        }

        private void whitespace() {
            while (offset < text.length() && " \n\r\t".indexOf(text.charAt(offset)) >= 0) offset++;
        }

        private Object value() {
            whitespace();
            char token = text.charAt(offset++);
            Object result;
            if (token == '{') {
                Map<String, Object> object = new LinkedHashMap<>();
                whitespace();
                if (text.charAt(offset) != '}') {
                    do {
                        String key = (String) value();
                        assertEquals(':', text.charAt(offset++));
                        assertFalse(object.containsKey(key));
                        object.put(key, value());
                    } while (consume(','));
                }
                assertEquals('}', text.charAt(offset++));
                result = object;
            } else if (token == '[') {
                List<Object> array = new ArrayList<>();
                whitespace();
                if (text.charAt(offset) != ']') {
                    do { array.add(value()); } while (consume(','));
                }
                assertEquals(']', text.charAt(offset++));
                result = array;
            } else if (token == '"') {
                StringBuilder string = new StringBuilder();
                while (text.charAt(offset) != '"') {
                    char c = text.charAt(offset++);
                    assertTrue(c >= 32, "unescaped JSON control character");
                    if (c != '\\') string.append(c);
                    else {
                        char escape = text.charAt(offset++);
                        string.append(switch (escape) {
                            case '"', '\\', '/' -> escape;
                            case 'b' -> '\b';
                            case 'f' -> '\f';
                            case 'n' -> '\n';
                            case 'r' -> '\r';
                            case 't' -> '\t';
                            case 'u' -> {
                                char code = (char) Integer.parseInt(text.substring(offset, offset + 4), 16);
                                offset += 4;
                                yield code;
                            }
                            default -> throw new AssertionError("Invalid JSON escape " + escape);
                        });
                    }
                }
                offset++;
                result = string.toString();
            } else if (token == 'n') {
                assertEquals("ull", text.substring(offset, offset + 3));
                offset += 3;
                result = null;
            } else if (token == 't' || token == 'f') {
                String rest = token == 't' ? "rue" : "alse";
                assertEquals(rest, text.substring(offset, offset + rest.length()));
                offset += rest.length();
                result = token == 't';
            } else {
                assertTrue(Character.isDigit(token));
                int start = offset - 1;
                while (offset < text.length() && Character.isDigit(text.charAt(offset))) offset++;
                result = Integer.valueOf(text.substring(start, offset));
            }
            whitespace();
            return result;
        }

        private boolean consume(char token) {
            whitespace();
            if (text.charAt(offset) != token) return false;
            offset++;
            return true;
        }
    }
}
