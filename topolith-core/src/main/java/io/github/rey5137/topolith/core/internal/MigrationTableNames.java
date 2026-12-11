package io.github.rey5137.topolith.core.internal;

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
import java.util.function.Function;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import io.github.rey5137.topolith.core.Incubating;

/** Literal table declarations shared by R-REP-02 and R-ARCH-08. */
@Incubating
public final class MigrationTableNames {
    private static final Pattern SQL_TOKEN = Pattern.compile(
            "(\"(?:[^\"]|\"\")+\"|`(?:[^`]|``)+`|\\[(?:[^\\]]|\\]\\])+]|\\p{javaJavaIdentifierPart}+)"
                    + "|[^\\p{javaWhitespace}]");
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

    private MigrationTableNames() { }

    /** A literal table name with its catalog and schema, each empty when the script leaves it out (D-224). */
    @Incubating
    public record Table(String catalog, String schema, String name) implements Comparable<Table> {
        private static final Comparator<Table> ORDER = Comparator.comparing(Table::catalog)
                .thenComparing(Table::schema).thenComparing(Table::name);

        public Table {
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
        public String placeholder() {
            return catalog.contains("${") ? catalog : schema.contains("${") ? schema : "";
        }

        @Override
        public int compareTo(Table other) { return ORDER.compare(this, other); }

        @Override
        public String toString() {
            return (catalog.isEmpty() ? "" : catalog + ".") + (schema.isEmpty() ? "" : schema + ".") + name;
        }
    }

    public static boolean supported(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".sql") || lower.endsWith(".xml")
                || lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".json");
    }

    public static String moduleOf(String path) {
        String root = "db/modules/";
        if (!path.startsWith(root)) return null;
        int slash = path.indexOf('/', root.length());
        return slash > root.length() ? path.substring(root.length(), slash) : null;
    }

    private static final Pattern SQL_INCLUDE =
            Pattern.compile("(?im)^--(includeAll|include) +(?:file|path):([^\\s]+)([^\\r\\n]*)");

    @Incubating
    public record Reference(String path, boolean relative, String kind) {
        public boolean directory() { return kind.equals("includeAll"); }
        public boolean changelog() { return directory() || kind.equals("include"); }
    }

    /** Reads name declarations and includes. The caller decodes YAML and JSON documents. */
    public static Optional<Set<Table>> read(String path, String text, List<Reference> references, boolean createdOnly,
            Function<String, Iterable<Object>> structuredDocuments) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".sql")) {
            var directives = SQL_INCLUDE.matcher(text);
            while (directives.find()) {
                references.add(new Reference(directives.group(2),
                        directives.group(3).contains("relativeToChangelogFile:true"),
                        directives.group(1).equalsIgnoreCase("includeAll") ? "includeAll" : "include"));
            }
            var names = new TableNames();
            names.sql(text, createdOnly);
            return names.result();
        }
        if (lower.endsWith(".xml")) return xml(text, references, createdOnly);
        return structured(structuredDocuments.apply(text), references, createdOnly);
    }

    public static Set<Table> createdInSql(String text) {
        return createdInSql(text, () -> { });
    }

    public static Set<Table> createdInSql(String text, Runnable unreadable) {
        Set<Table> names = new TreeSet<>();
        sql(text, true, names, unreadable);
        return names;
    }

    private record Token(String text, boolean identifier, int end) { }

    private static void sql(String text, boolean createdOnly, Set<Table> names, Runnable unreadable) {
        String code = sqlCode(text);
        List<Token> tokens = new ArrayList<>();
        var matcher = SQL_TOKEN.matcher(code);
        while (matcher.find()) tokens.add(new Token(matcher.group(), matcher.group(1) != null, matcher.end()));
        for (int i = 0; i < tokens.size(); i++) {
            boolean create = keyword(tokens, i, "CREATE");
            if (!create && (createdOnly || !keyword(tokens, i, "ALTER"))) continue;
            int next = i + 1;
            if (create && keyword(tokens, next, "UNLOGGED")) next++;
            if (!keyword(tokens, next++, "TABLE")) continue;
            if (keyword(tokens, next, "IF")) {
                next++;
                if (keyword(tokens, next, "NOT")) next++;
                if (!keyword(tokens, next++, "EXISTS")) continue;
            }
            if (keyword(tokens, next, "ONLY")) next++;
            int first = next;
            while (isIdentifier(tokens, next) && keyword(tokens, next + 1, ".")) next += 2;
            if (!isIdentifier(tokens, next) || !endsName(code, tokens.get(next).end(), create)) {
                unreadable.run();
                continue;
            }
            List<String> parts = new ArrayList<>();
            for (int part = first; part <= next; part += 2) {
                String name = tokens.get(part).text();
                parts.add(createdOnly ? name : identifier(name));
            }
            names.add(Table.of(parts));
            i = next;
        }
    }

    private static boolean isIdentifier(List<Token> tokens, int index) {
        return index < tokens.size() && tokens.get(index).identifier();
    }

    private static boolean endsName(String code, int end, boolean create) {
        if (end == code.length()) return true;
        char next = code.charAt(end);
        return Character.isWhitespace(next) || next == '(' || next == ';' || (!create && next == '*');
    }

    private static boolean keyword(List<Token> tokens, int index, String word) {
        return index < tokens.size() && tokens.get(index).text().equalsIgnoreCase(word);
    }

    private static String identifier(String token) {
        char quote = token.charAt(0);
        if (quote != '"' && quote != '`' && quote != '[') return token;
        String close = quote == '[' ? "]" : String.valueOf(quote);
        return token.substring(1, token.length() - 1).replace(close + close, close);
    }

    private static String sqlCode(String text) {
        StringBuilder code = new StringBuilder();
        var dollar = DOLLAR.matcher(text);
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
                code.append(c == '\'' ? "?" : text.substring(i, end));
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
                if (c == '$' && (i == 0 || !Character.isJavaIdentifierPart(text.codePointBefore(i)))
                        && dollar.region(i, text.length()).lookingAt()) {
                    String quote = dollar.group();
                    int end = text.indexOf(quote, dollar.end());
                    i = end < 0 ? text.length() : end + quote.length();
                    code.append('?');
                } else { code.append(c); i++; }
            }
        }
        return code.toString();
    }

    private static final class TableNames {
        private final Set<Table> tables = new TreeSet<>();
        private boolean unreadable;

        void add(Table table) {
            tables.add(table);
        }

        void sql(String text, boolean createdOnly) {
            MigrationTableNames.sql(text, createdOnly, tables, () -> unreadable = true);
        }

        Optional<Set<Table>> result() {
            return unreadable ? Optional.empty() : Optional.of(tables);
        }
    }

    private static Optional<Set<Table>> xml(String text, List<Reference> references, boolean createdOnly) {
        var names = new TableNames();
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            var reader = factory.createXMLStreamReader(new StringReader(text));
            try {
                while (reader.hasNext()) {
                    if (reader.next() == javax.xml.stream.XMLStreamConstants.START_ELEMENT) {
                        String element = reader.getLocalName();
                        if (createdOnly && element.equals("rollback")) {
                            skipElement(reader);
                            continue;
                        }
                        if (createdOnly && element.equals("sql")) {
                            names.sql(reader.getElementText(), true);
                            continue;
                        }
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
                        if (name != null && tableChange(element, createdOnly)) {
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
        return names.result();
    }

    private static void skipElement(XMLStreamReader reader) throws XMLStreamException {
        int depth = 1;
        while (depth > 0 && reader.hasNext()) {
            reader.next();
            if (reader.isStartElement()) depth++;
            if (reader.isEndElement()) depth--;
        }
    }

    private static Optional<Set<Table>> structured(Iterable<Object> documents, List<Reference> references,
            boolean createdOnly) {
        var names = new TableNames();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object document : documents) collectChanges(document, names, references, seen, createdOnly);
        return names.result();
    }

    private static boolean tableChange(Object kind, boolean createdOnly) {
        return createdOnly ? "createTable".equals(kind) : kind instanceof String name && TABLE_CHANGES.contains(name);
    }

    private static void collectChanges(Object value, TableNames names, List<Reference> references, Set<Object> seen,
            boolean createdOnly) {
        if (value == null || !seen.add(value)) return;
        if (value instanceof Map<?, ?> mapping) {
            for (var entry : mapping.entrySet()) {
                if (tableChange(entry.getKey(), createdOnly) && entry.getValue() instanceof Map<?, ?> change
                        && change.get("tableName") instanceof String table) {
                    names.add(new Table(text(change.get("catalogName")), text(change.get("schemaName")), table));
                }
                if (entry.getKey() instanceof String kind && entry.getValue() instanceof Map<?, ?> change) {
                    if (createdOnly && kind.equals("sql") && change.get("sql") instanceof String sql) {
                        names.sql(sql, true);
                    }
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
                if (!"preConditions".equals(entry.getKey()) && !"preconditions".equals(entry.getKey())
                        && !(createdOnly && "rollback".equals(entry.getKey()))) {
                    collectChanges(entry.getValue(), names, references, seen, createdOnly);
                }
            }
        } else if (value instanceof Iterable<?> sequence) {
            for (Object child : sequence) collectChanges(child, names, references, seen, createdOnly);
        }
    }

    private static String text(Object value) { return value instanceof String string ? string : ""; }
}
