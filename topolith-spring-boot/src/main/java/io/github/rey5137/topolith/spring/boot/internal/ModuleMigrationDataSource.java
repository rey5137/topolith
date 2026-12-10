package io.github.rey5137.topolith.spring.boot.internal;

import javax.sql.DataSource;

import io.github.rey5137.topolith.core.Incubating;

/** The actual JDBC destination of a Topolith-managed module migration runner. */
@Incubating
public interface ModuleMigrationDataSource {
    String moduleId();
    DataSource dataSource();
    default Object migrationRunner() { return null; }
}
