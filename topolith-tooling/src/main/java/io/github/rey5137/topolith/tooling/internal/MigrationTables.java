package io.github.rey5137.topolith.tooling.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.github.rey5137.topolith.core.internal.MigrationTableNames;
import io.github.rey5137.topolith.core.internal.MigrationTableNames.Reference;
import io.github.rey5137.topolith.core.internal.MigrationTableNames.Table;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

final class MigrationTables {
    private MigrationTables() { }

    static Set<Table> touched(ClassPathModel.Migration migration) {
        return read(migration).orElse(Set.of());
    }

    static Optional<Set<Table>> read(ClassPathModel.Migration migration) {
        return read(migration, new ArrayList<>());
    }

    static Optional<Set<Table>> read(ClassPathModel.Migration migration, List<Reference> references) {
        try {
            return MigrationTableNames.read(migration.path(), migration.text(), references, false, text -> {
                var options = new LoaderOptions();
                options.setCodePointLimit(Integer.MAX_VALUE);
                return new Yaml(new SafeConstructor(options)).loadAll(text);
            });
        } catch (YAMLException invalid) {
            return Optional.empty();
        }
    }
}
