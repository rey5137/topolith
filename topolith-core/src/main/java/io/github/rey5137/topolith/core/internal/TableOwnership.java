package io.github.rey5137.topolith.core.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;

/** The module claims and connection-relative table identities from R-ARCH-08. */
@Incubating
public final class TableOwnership {
    private final Map<Identity, Claim> owners;

    public TableOwnership(Topology topology, Collection<Claim> claims, Map<String, Naming> namingByDataSource) {
        var internal = topology.internal();
        Map<Identity, Claim> found = new HashMap<>();
        for (Claim claim : claims) {
            if (claim.module() == null || !internal.contains(claim.module())) continue;
            Identity table = namingByDataSource.get(claim.dataSource()).identify(claim.dataSource(), claim.name());
            Claim existing = found.putIfAbsent(table, claim);
            if (existing != null && !existing.module().equals(claim.module())) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0102,
                        "Table '" + table.resolvedName() + "' on DataSource '" + table.dataSource()
                                + "' is claimed by module '" + existing.module() + "' (" + existing.source()
                                + ") and module '" + claim.module() + "' (" + claim.source() + ").",
                        "Keep each table on this DataSource owned by one module."));
            }
        }
        owners = Map.copyOf(found);
    }

    /** Empty means the table belongs to the host. */
    public Optional<String> owner(Identity table) {
        return Optional.ofNullable(owners.get(table)).map(Claim::module);
    }

    @Incubating
    public record Claim(String dataSource, Name name, String module, String source) { }

    /** A name as written, retaining any identifier delimiters until it is resolved. */
    @Incubating
    public record Name(String catalog, String schema, String table) {
        public Name {
            catalog = Objects.requireNonNullElse(catalog, "");
            schema = Objects.requireNonNullElse(schema, "");
            Objects.requireNonNull(table);
        }

        /** R-REP-02 name precedence shared by managed entities and static class-file analysis. */
        public static Name mapped(String catalog, String schema, String table, String entity, Supplier<String> type) {
            if (!table.isEmpty()) return new Name(catalog, schema, table);
            return new Name(catalog, schema, entity.isEmpty() ? type.get() : entity);
        }
    }

    @Incubating
    public record Naming(String defaultSchema, boolean upperCase, boolean lowerCase) {
        public Naming {
            defaultSchema = Objects.requireNonNullElse(defaultSchema, "");
        }

        public static Naming from(Connection connection) throws SQLException {
            var metadata = connection.getMetaData();
            return new Naming(connection.getSchema(), metadata.storesUpperCaseIdentifiers(),
                    metadata.storesLowerCaseIdentifiers());
        }

        public Identity identify(String dataSource, Name name) {
            String schema = name.schema().isEmpty() ? defaultSchema : identifier(name.schema());
            return new Identity(dataSource, identifier(name.catalog()), schema, identifier(name.table()));
        }

        private String identifier(String text) {
            if (text.length() >= 2) {
                char open = text.charAt(0);
                char close = open == '[' ? ']' : open;
                if ((open == '"' || open == '`' || open == '[') && text.charAt(text.length() - 1) == close) {
                    String delimiter = String.valueOf(close);
                    return text.substring(1, text.length() - 1).replace(delimiter + delimiter, delimiter);
                }
            }
            if (upperCase) return text.toUpperCase(Locale.ROOT);
            if (lowerCase) return text.toLowerCase(Locale.ROOT);
            return text;
        }
    }

    @Incubating
    public record Identity(String dataSource, String catalog, String schema, String table) {
        public String resolvedName() {
            return prefix(catalog) + prefix(schema) + component(table);
        }

        private static String prefix(String name) {
            return name.isEmpty() ? "" : component(name) + ".";
        }

        private static String component(String name) {
            // Quote delimiters inside an identifier so the displayed name keeps the same component boundaries.
            return name.indexOf('.') >= 0 || name.indexOf('"') >= 0
                    ? '"' + name.replace("\"", "\"\"") + '"' : name;
        }
    }
}
