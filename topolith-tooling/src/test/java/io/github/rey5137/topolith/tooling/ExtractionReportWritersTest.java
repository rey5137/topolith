package io.github.rey5137.topolith.tooling;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExtractionReportWritersTest {
    @Test
    void ac_rep_02_markdown_and_json_have_equivalent_content_and_stable_order() {
        for (List<String> findings : List.of(List.<String>of(), List.of("first finding", "second finding"))) {
            ExtractionReport report = new ExtractionReport("payment",
                    new ExtractionReport.InputsSummary(2, 3, 4, 5, 6, 1), findings);
            String json = ReportWriters.json(report);
            String markdown = ReportWriters.markdown(report);
            Map<String, Object> parsedJson = parseJson(json);
            Map<String, Object> parsedMarkdown = parseMarkdown(markdown);
            assertEquals(Map.of("report-version", 1, "module-id", "payment",
                    "inputs", Map.of("modules", 2, "apis", 3, "baselines", 4, "migrations", 5,
                            "classes", 6, "skipped-classes", 1),
                    "findings", findings), parsedJson);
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
                new ExtractionReport.InputsSummary(0, 0, 0, 0, 0, 0), List.of(value, ""));
        Map<String, Object> json = parseJson(ReportWriters.json(report));
        assertEquals(value, json.get("module-id"));
        assertEquals(List.of(value, ""), json.get("findings"));
        assertEquals(json, parseMarkdown(ReportWriters.markdown(report)));
        assertTrue(ReportWriters.json(report).contains("\\u0000\\u001f"));
        assertTrue(ReportWriters.markdown(report).contains("&amp;&lt;&gt;"));
    }

    private static Map<String, Object> parseMarkdown(String text) {
        Map<String, Object> report = new LinkedHashMap<>();
        Map<String, Object> inputs = new LinkedHashMap<>();
        List<String> findings = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.startsWith("report-version: ")) {
                report.put("report-version", Integer.parseInt(line.substring("report-version: ".length())));
            } else if (line.startsWith("| module-id | ")) {
                report.put("module-id", decodeMarkdown(line.substring(14, line.length() - 2)));
            } else if (line.matches("\\| (modules|apis|baselines|migrations|classes|skipped-classes) \\| [0-9]+ \\|")) {
                String[] cells = line.split("\\|");
                inputs.put(cells[1].strip(), Integer.parseInt(cells[2].strip()));
            } else if (line.startsWith("- ")) findings.add(decodeMarkdown(line.substring(2)));
        }
        report.put("inputs", inputs);
        report.put("findings", findings);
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
    private static Map<String, Object> parseJson(String text) {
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
