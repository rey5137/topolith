package io.github.rey5137.topolith.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.internal.Identity;

/**
 * The packaged baseline of frozen boundary violations of one module, {@code META-INF/topolith/baseline/<id>.txt}
 * (R-ARCH-03). It stores class references, cross-owner table pairs and the one-time table freeze marker.
 * Blank lines and lines starting with {@code #} are ignored.
 */
@Incubating
public final class BoundaryBaseline {
    /** The resource directory of the baseline files. */
    public static final String DIRECTORY = "META-INF/topolith/baseline/";
    private static final String SEPARATOR = " -> ";
    private static final String TABLE_FROZEN = "table-frozen";
    private static final String QUOTED = "\"(?:[^\"]++|\"\")++\"";
    private static final String UNQUOTED_IDENTIFIER = "[^\\s.:\"\\p{Cntrl}]+";
    private static final Pattern UNQUOTED = Pattern.compile(UNQUOTED_IDENTIFIER, Pattern.UNICODE_CHARACTER_CLASS);
    private static final String IDENTIFIER = "(?:" + UNQUOTED_IDENTIFIER + "|" + QUOTED + ")";
    private static final String BEAN_SPECIAL = "[.:\"\\s\\p{javaWhitespace}\\p{Cntrl}]|->";
    private static final Pattern QUOTE_BEAN = Pattern.compile(BEAN_SPECIAL, Pattern.UNICODE_CHARACTER_CLASS);
    private static final String BEAN = "(?:" + QUOTED + "|(?:(?!" + BEAN_SPECIAL + ").)++)";
    private static final String TABLE = IDENTIFIER + "(?:\\." + IDENTIFIER + "){0,2}|"
            + IDENTIFIER + "\\.\\." + IDENTIFIER;
    // Consume a complete table entry before splitting at line breaks, which a quoted bean name can contain.
    private static final Pattern LINE = Pattern.compile("\\G(?:\\h*table (?<module>\\S+) -> "
            + "(?<bean>" + BEAN + "):(?<table>" + TABLE + ")\\h*"
            + "|(?<other>.*?))(?:\\R|\\z)", Pattern.DOTALL | Pattern.UNICODE_CHARACTER_CLASS);

    private BoundaryBaseline() {
    }

    /** One frozen violation: {@code referencing} depends on {@code referenced}. */
    public record Violation(String referencing, String referenced) implements Comparable<Violation> {
        @Override
        public int compareTo(Violation other) {
            int byFrom = referencing.compareTo(other.referencing);
            return byFrom != 0 ? byFrom : referenced.compareTo(other.referenced);
        }

        @Override
        public String toString() {
            return referencing + SEPARATOR + referenced;
        }
    }

    /** A frozen cross-owner pair for one DataSource bean and resolved table name. */
    @Incubating
    public record TablePair(String module, String dataSource, String table) {
        public TablePair {
            Objects.requireNonNull(dataSource);
        }

        @Override
        public String toString() {
            String bean = QUOTE_BEAN.matcher(dataSource).find() ? quote(dataSource) : dataSource;
            return "table " + module + SEPARATOR + bean + ":" + table;
        }
    }

    /** Encodes one resolved catalog, schema or table identifier for a baseline table name. */
    @Incubating
    public static String formatTableIdentifier(String name) {
        return UNQUOTED.matcher(name).matches() ? name : quote(name);
    }

    private static String quote(String name) {
        return '"' + name.replace("\"", "\"\"") + '"';
    }

    /** All entries in one module's packaged baseline. */
    @Incubating
    public record Contents(Set<Violation> violations, Set<TablePair> tables, boolean tableFrozen) {
        public Contents {
            violations = Collections.unmodifiableSet(new LinkedHashSet<>(violations));
            tables = Set.copyOf(tables);
        }
    }

    /** The resource path of the baseline of module {@code id}. */
    public static String resource(String id) {
        return DIRECTORY + id + ".txt";
    }

    /** Renders the violations sorted and without duplicates, one per line, under a {@code #} header. */
    public static String format(Collection<Violation> violations) {
        return format(new Contents(Set.copyOf(violations), Set.of(), false));
    }

    /** Renders the class references and table pairs in sorted order, followed by any freeze marker. */
    public static String format(Contents baseline) {
        StringBuilder text = new StringBuilder("# Frozen boundary violations: <referencing class> -> <referenced "
                + "class>\n");
        new TreeSet<>(baseline.violations()).forEach(violation -> text.append(violation).append('\n'));
        baseline.tables().stream().map(TablePair::toString).sorted().forEach(pair -> text.append(pair).append('\n'));
        if (baseline.tableFrozen()) {
            text.append(TABLE_FROZEN).append('\n');
        }
        return text.toString();
    }

    /** Parses baseline text; throws {@link IllegalArgumentException} naming the first malformed line. */
    public static Set<Violation> parse(String text) {
        return new LinkedHashSet<>(parseContents(text).violations());
    }

    /** Reads class references, table pairs and the marker, validating every line. */
    public static Contents parseContents(String text) {
        return parseContents(text, true);
    }

    private static Contents parseContents(String text, boolean classReferences) {
        Set<Violation> violations = new LinkedHashSet<>();
        Set<TablePair> tables = new LinkedHashSet<>();
        boolean tableFrozen = false;
        var lines = LINE.matcher(text);
        while (lines.find()) {
            String module = lines.group("module");
            if (module != null) {
                if (!Identity.validId(module)) {
                    throw malformedTableLine(lines.group().strip());
                }
                String bean = lines.group("bean");
                if (bean.startsWith("\"")) {
                    bean = bean.substring(1, bean.length() - 1).replace("\"\"", "\"");
                }
                tables.add(new TablePair(module, bean, lines.group("table")));
                continue;
            }
            String line = lines.group("other").strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.equals(TABLE_FROZEN)) {
                tableFrozen = true;
                continue;
            }
            if (line.equals("table") || line.startsWith("table ") || line.startsWith("table\t")) {
                throw malformedTableLine(line);
            }
            if (!classReferences) continue;
            int at = line.indexOf(SEPARATOR);
            if (at <= 0 || at + SEPARATOR.length() >= line.length() || line.indexOf(SEPARATOR, at + 1) >= 0) {
                throw new IllegalArgumentException("Malformed baseline line '" + line + "': expected "
                        + "'<referencing class> -> <referenced class>'");
            }
            violations.add(new Violation(line.substring(0, at).strip(),
                    line.substring(at + SEPARATOR.length()).strip()));
        }
        return new Contents(violations, tables, tableFrozen);
    }

    private static IllegalArgumentException malformedTableLine(String line) {
        return new IllegalArgumentException("Malformed baseline line '" + line + "': expected "
                + "'table <module> -> <DataSource>:<table name>' with a valid module id "
                + "and a table name of the form table, schema.table, catalog.schema.table or catalog..table");
    }

    /** Parses a baseline resource as UTF-8 and closes the stream. */
    public static Set<Violation> parse(InputStream in) {
        return new LinkedHashSet<>(parseContents(in).violations());
    }

    /** Parses the entire baseline resource as UTF-8 and closes the stream. */
    public static Contents parseContents(InputStream in) {
        return parseContents(in, true);
    }

    private static Contents parseContents(InputStream in, boolean classReferences) {
        try (in) {
            return parseContents(new String(in.readAllBytes(), StandardCharsets.UTF_8), classReferences);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads a named baseline resource, diagnosing malformed text as TL0030. */
    public static Contents readContents(InputStream in, String source) {
        return readContents(in, source, true);
    }

    /** Reads table entries and the marker when regenerating class references from the frozen store. */
    public static Contents readTableEntries(InputStream in, String source) {
        return readContents(in, source, false);
    }

    private static Contents readContents(InputStream in, String source, boolean classReferences) {
        try {
            return parseContents(in, classReferences);
        } catch (IllegalArgumentException e) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0030,
                    "Malformed baseline '" + source + "': " + e.getMessage(),
                    "Repair table lines by hand and regenerate class references with TopolithBaseline.generate(...)."));
        }
    }
}
