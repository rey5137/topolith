package io.github.rey5137.topolith.tooling.internal;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** Literal table names only; no naming strategy or SQL expression inference (R-REP-04). */
final class MigrationTables {
    private static final String IDENTIFIER = "(?:\"(?:[^\"]|\"\")+\"|`[^`]+`|\\[[^]]+]|[\\w$]+)";
    private static final Pattern SQL_TOKEN = Pattern.compile(IDENTIFIER + "|\\S");
    private static final Set<String> TABLE_CHANGES = Set.of("createTable", "addColumn", "dropColumn",
            "modifyDataType", "renameColumn", "addNotNullConstraint", "dropNotNullConstraint",
            "addDefaultValue", "dropDefaultValue", "addPrimaryKey", "dropPrimaryKey", "addUniqueConstraint",
            "dropUniqueConstraint", "addAutoIncrement", "addCheckConstraint", "dropCheckConstraint",
            "setTableRemarks", "setColumnRemarks");
    private static final Map<String, String> REFERENCE_ATTRIBUTES = Map.of(
            "include", "file", "includeAll", "path", "sqlFile", "path", "loadData", "file",
            "loadUpdateData", "file", "createProcedure", "path", "createView", "path");
    private static final List<String> COLUMN_FILES = List.of("valueBlobFile", "valueClobFile");
    private static final Pattern DOLLAR = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$");

    private MigrationTables() { }

    /** A literal table name with its catalog and schema, each empty when the script leaves it out (D-224). */
    record Table(String catalog, String schema, String name) implements Comparable<Table> {
        private static final Comparator<Table> ORDER = Comparator.comparing(Table::catalog)
                .thenComparing(Table::schema).thenComparing(Table::name);

        Table {
            catalog = catalog == null ? "" : catalog;
            schema = schema == null ? "" : schema;
        }

        /** The last three parts of a dotted SQL name: catalog, schema, table. */
        static Table of(List<String> parts) {
            int size = parts.size();
            return new Table(size > 2 ? parts.get(size - 3) : "", size > 1 ? parts.get(size - 2) : "",
                    parts.get(size - 1));
        }

        /** The catalog or schema that holds a Liquibase {@code ${...}} placeholder, whose value is not visible. */
        String placeholder() {
            return catalog.contains("${") ? catalog : schema.contains("${") ? schema : "";
        }

        @Override
        public int compareTo(Table other) { return ORDER.compare(this, other); }

        @Override
        public String toString() {
            return (catalog.isEmpty() ? "" : catalog + ".") + (schema.isEmpty() ? "" : schema + ".") + name;
        }
    }

    static Set<Table> touched(ClassPathModel.Migration migration) {
        return read(migration).orElse(Set.of());
    }

    private static final Pattern SQL_INCLUDE =
            Pattern.compile("(?im)^--(includeAll|include) +(?:file|path):([^\\s]+)([^\\r\\n]*)");

    record Reference(String path, boolean relative, String kind) {
        boolean directory() { return kind.equals("includeAll"); }
        boolean changelog() { return directory() || kind.equals("include"); }
    }

    /** The literal tables a script touches, or empty when the script cannot be parsed. */
    static Optional<Set<Table>> read(ClassPathModel.Migration migration) {
        return read(migration, new ArrayList<>());
    }

    static Optional<Set<Table>> read(ClassPathModel.Migration migration, List<Reference> references) {
        String path = migration.path().toLowerCase(Locale.ROOT);
        if (path.endsWith(".sql")) {
            var directives = SQL_INCLUDE.matcher(migration.text());
            while (directives.find()) {
                references.add(new Reference(directives.group(2),
                        directives.group(3).contains("relativeToChangelogFile:true"),
                        directives.group(1).equalsIgnoreCase("includeAll") ? "includeAll" : "include"));
            }
            return Optional.of(sql(migration.text()));
        }
        if (path.endsWith(".xml")) return xml(migration.text(), references);
        return yaml(migration.text(), references);
    }

    private static Set<Table> sql(String text) {
        Set<Table> names = new TreeSet<>();
        List<String> tokens = new ArrayList<>();
        var matcher = SQL_TOKEN.matcher(sqlCode(text));
        while (matcher.find()) tokens.add(matcher.group());
        for (int i = 0; i < tokens.size(); i++) {
            if (!keyword(tokens, i, "CREATE") && !keyword(tokens, i, "ALTER")) continue;
            int next = i + 1;
            if (!keyword(tokens, next++, "TABLE")) continue;
            if (keyword(tokens, next, "IF")) {
                next++;
                if (keyword(tokens, next, "NOT")) next++;
                if (!keyword(tokens, next++, "EXISTS")) continue;
            }
            if (keyword(tokens, next, "ONLY")) next++;
            if (next >= tokens.size() || !tokens.get(next).matches(IDENTIFIER)) continue;
            List<String> parts = new ArrayList<>(List.of(identifier(tokens.get(next++))));
            while (next + 1 < tokens.size() && tokens.get(next).equals(".")
                    && tokens.get(next + 1).matches(IDENTIFIER)) {
                parts.add(identifier(tokens.get(next + 1)));
                next += 2;
            }
            names.add(Table.of(parts));
            i = next - 1;
        }
        return names;
    }

    private static boolean keyword(List<String> tokens, int index, String word) {
        return index < tokens.size() && tokens.get(index).equalsIgnoreCase(word);
    }

    private static String identifier(String token) {
        char quote = token.charAt(0);
        if (quote != '"' && quote != '`' && quote != '[') return token;
        String close = quote == '[' ? "]" : String.valueOf(quote);
        return token.substring(1, token.length() - 1).replace(close + close, close);
    }

    private static String sqlCode(String text) {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                char close = c == '[' ? ']' : c;
                int end = i + 1;
                while (end < text.length()) {
                    if (text.charAt(end++) == close) {
                        if (end < text.length() && text.charAt(end) == close) end++;
                        else break;
                    }
                }
                code.append(c == '\'' ? " ? " : text.substring(i, end));
                i = end;
            } else if (text.startsWith("--", i)) {
                int end = text.indexOf('\n', i + 2);
                i = end < 0 ? text.length() : end;
                code.append(' ');
            } else if (text.startsWith("/*", i)) {
                int depth = 1;
                i += 2;
                while (i < text.length() && depth > 0) {
                    if (text.startsWith("/*", i)) { depth++; i += 2; }
                    else if (text.startsWith("*/", i)) { depth--; i += 2; }
                    else i++;
                }
                code.append(' ');
            } else {
                var dollar = DOLLAR.matcher(text).region(i, text.length());
                if (c == '$' && dollar.lookingAt()) {
                    String quote = dollar.group();
                    int end = text.indexOf(quote, dollar.end());
                    i = end < 0 ? text.length() : end + quote.length();
                    code.append(" ? ");
                } else { code.append(c); i++; }
            }
        }
        return code.toString();
    }

    private static Optional<Set<Table>> xml(String text, List<Reference> references) {
        Set<Table> names = new TreeSet<>();
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            var reader = factory.createXMLStreamReader(new StringReader(text));
            try {
                while (reader.hasNext()) {
                    if (reader.next() == javax.xml.stream.XMLStreamConstants.START_ELEMENT) {
                        String element = reader.getLocalName();
                        String attribute = REFERENCE_ATTRIBUTES.get(element);
                        if (attribute != null) {
                            String path = reader.getAttributeValue(null, attribute);
                            if (path != null) references.add(new Reference(path, Boolean.parseBoolean(
                                    reader.getAttributeValue(null, "relativeToChangelogFile")), element));
                        }
                        if (element.equals("column")) {
                            for (String field : COLUMN_FILES) {
                                String path = reader.getAttributeValue(null, field);
                                if (path != null) references.add(new Reference(path, true, field));
                            }
                        }
                        String name = reader.getAttributeValue(null, "tableName");
                        if (name != null && TABLE_CHANGES.contains(reader.getLocalName())) {
                            names.add(new Table(reader.getAttributeValue(null, "catalogName"),
                                    reader.getAttributeValue(null, "schemaName"), name));
                        }
                    }
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException invalid) {
            return Optional.empty();
        }
        return Optional.of(names);
    }

    private static Optional<Set<Table>> yaml(String text, List<Reference> references) {
        Set<Table> names = new TreeSet<>();
        var options = new LoaderOptions();
        options.setCodePointLimit(Integer.MAX_VALUE);
        var parser = new Yaml(new SafeConstructor(options));
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (Object document : parser.loadAll(text)) collectChanges(document, names, references, seen);
        } catch (YAMLException invalid) {
            return Optional.empty();
        }
        return Optional.of(names);
    }

    private static void collectChanges(Object value, Set<Table> names, List<Reference> references, Set<Object> seen) {
        if (value == null || !seen.add(value)) return;
        if (value instanceof Map<?, ?> mapping) {
            for (var entry : mapping.entrySet()) {
                if (TABLE_CHANGES.contains(entry.getKey()) && entry.getValue() instanceof Map<?, ?> change
                        && change.get("tableName") instanceof String table) {
                    names.add(new Table(text(change.get("catalogName")), text(change.get("schemaName")), table));
                }
                if (entry.getKey() instanceof String kind && entry.getValue() instanceof Map<?, ?> change) {
                    String attribute = REFERENCE_ATTRIBUTES.get(kind);
                    if (attribute != null && change.get(attribute) instanceof String path) {
                        references.add(new Reference(path, Boolean.parseBoolean(
                                String.valueOf(change.get("relativeToChangelogFile"))), kind));
                    }
                    if (kind.equals("column")) {
                        for (String field : COLUMN_FILES) {
                            if (change.get(field) instanceof String path) {
                                references.add(new Reference(path, true, field));
                            }
                        }
                    }
                }
                if (!"preConditions".equals(entry.getKey()) && !"preconditions".equals(entry.getKey())) {
                    collectChanges(entry.getValue(), names, references, seen);
                }
            }
        } else if (value instanceof Iterable<?> sequence) {
            for (Object child : sequence) collectChanges(child, names, references, seen);
        }
    }

    private static String text(Object value) { return value instanceof String string ? string : ""; }
}
