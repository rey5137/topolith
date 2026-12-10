package io.github.rey5137.topolith.spring.test;

import java.util.List;
import java.util.Optional;

import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.MigrationTableNames;
import io.github.rey5137.topolith.core.internal.TableOwnership.Claim;
import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

final class TableClaims {
    private TableClaims() { }

    static Optional<Claim> fromEntity(Topology topology, String dataSource, Class<?> type) {
        return topology.ownerOfClass(type.getName()).filter(topology.internal()::contains).flatMap(module -> {
            Entity entity = type.getAnnotation(Entity.class);
            if (entity == null) return Optional.empty();
            Table table = type.getAnnotation(Table.class);
            Name name = Name.mapped(table == null ? "" : table.catalog(), table == null ? "" : table.schema(),
                    table == null ? "" : table.name(), entity.name(), type::getSimpleName);
            return Optional.of(new Claim(dataSource, name, module, type.getName()));
        });
    }

    static List<Claim> fromSql(String bean, String module, String source, String text, String defaultSchema) {
        return MigrationTableNames.createdInSql(text).stream()
                .map(table -> create(bean, module, source, table.catalog(), table.schema(), table.name(),
                        defaultSchema))
                .toList();
    }

    static Claim create(String bean, String module, String source, String catalog, String schema, String table,
            String defaultSchema) {
        String effectiveSchema = schema;
        if ((schema == null || schema.isEmpty()) && defaultSchema != null && !defaultSchema.isEmpty()) {
            effectiveSchema = "\"" + defaultSchema.replace("\"", "\"\"") + "\"";
        }
        return new Claim(bean, new Name(catalog, effectiveSchema, table), module, source);
    }
}
