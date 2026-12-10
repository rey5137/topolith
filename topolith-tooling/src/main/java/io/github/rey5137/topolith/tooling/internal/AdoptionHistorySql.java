package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.tooling.AdoptionPom;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

enum AdoptionHistorySql {
    H2("\"", "\"", "INT", "VARCHAR", "TIMESTAMP", "CURRENT_TIMESTAMP", "BOOLEAN"),
    POSTGRESQL("\"", "\"", "INTEGER", "VARCHAR", "TIMESTAMP", "now()", "BOOLEAN"),
    MYSQL("`", "`", "INT", "VARCHAR", "TIMESTAMP", "CURRENT_TIMESTAMP", "BOOL"),
    MARIADB("`", "`", "INT", "VARCHAR", "TIMESTAMP", "CURRENT_TIMESTAMP", "BOOL"),
    SQLSERVER("[", "]", "INT", "NVARCHAR", "DATETIME", "GETDATE()", "BIT"),
    ORACLE("\"", "\"", "NUMBER(10)", "VARCHAR2", "TIMESTAMP", "CURRENT_TIMESTAMP", "NUMBER(1)");

    // Liquibase preserves the spelling of reserved PostgreSQL table names as quoted identifiers.
    private static final Set<String> POSTGRESQL_RESERVED = Set.of(
            "ALL", "ANALYSE", "ANALYZE", "AND", "ANY", "ARRAY", "AS", "ASC", "ASYMMETRIC", "AUTHORIZATION",
            "BINARY", "BOTH", "CASE", "CAST", "CHECK", "COLLATE", "COLLATION", "COLUMN", "CONCURRENTLY",
            "CONSTRAINT", "CREATE", "CROSS", "CURRENT_CATALOG", "CURRENT_DATE", "CURRENT_ROLE", "CURRENT_SCHEMA",
            "CURRENT_TIME", "CURRENT_TIMESTAMP", "CURRENT_USER", "DEFAULT", "DEFERRABLE", "DESC", "DISTINCT", "DO",
            "ELSE", "END", "EXCEPT", "FALSE", "FETCH", "FOR", "FOREIGN", "FREEZE", "FROM", "FULL", "GRANT", "GROUP",
            "HAVING", "ILIKE", "IN", "INITIALLY", "INNER", "INTERSECT", "INTO", "IS", "ISNULL", "JOIN", "LATERAL",
            "LEADING", "LEFT", "LIKE", "LIMIT", "LOCALTIME", "LOCALTIMESTAMP", "NATURAL", "NOT", "NOTNULL", "NULL",
            "OFFSET", "ON", "ONLY", "OR", "ORDER", "OUTER", "OVERLAPS", "PLACING", "PRIMARY", "REFERENCES",
            "RETURNING", "RIGHT", "SELECT", "SESSION_USER", "SIMILAR", "SOME", "SYMMETRIC", "TABLE", "TABLESAMPLE",
            "THEN", "TO", "TRAILING", "TRUE", "UNION", "UNIQUE", "USER", "USING", "VARIADIC", "VERBOSE", "WHEN",
            "WHERE", "WINDOW", "WITH");

    private static final List<String> CHANGELOG_COLUMNS = List.of("ID", "AUTHOR", "FILENAME", "DATEEXECUTED",
            "ORDEREXECUTED", "EXECTYPE", "MD5SUM", "DESCRIPTION", "COMMENTS", "TAG", "LIQUIBASE", "CONTEXTS",
            "LABELS", "DEPLOYMENT_ID");
    private static final List<String> LOCK_COLUMNS = List.of("ID", "LOCKED", "LOCKGRANTED", "LOCKEDBY");

    private final String opening;
    private final String closing;
    private final String integer;
    private final String varchar;
    private final String timestamp;
    private final String now;
    private final String bool;

    AdoptionHistorySql(String opening, String closing, String integer, String varchar, String timestamp, String now,
                       String bool) {
        this.opening = opening;
        this.closing = closing;
        this.integer = integer;
        this.varchar = varchar;
        this.timestamp = timestamp;
        this.now = now;
        this.bool = bool;
    }

    static AdoptionHistorySql dialect(AdoptionPom pom, String override) {
        if (override != null && !override.isBlank()) {
            for (var dialect : values()) {
                if (dialect.name().equalsIgnoreCase(override.strip())) return dialect;
            }
            return null;
        }
        var drivers = pom.projects().stream().flatMap(project -> project.dependencies().stream())
                .filter(dependency -> !"test".equals(dependency.scope()) && !"import".equals(dependency.scope()))
                .filter(dependency -> dependency.declaresJdbcDriver() || supported(coordinate(dependency)) != null
                        || otherDriver(coordinate(dependency)))
                .map(AdoptionHistorySql::coordinate)
                .distinct().toList();
        return drivers.size() == 1 ? supported(drivers.getFirst()) : null;
    }

    private static String coordinate(AdoptionPom.Dependency dependency) {
        return dependency.groupId() + ":" + dependency.artifactId();
    }

    private static AdoptionHistorySql supported(String coordinate) {
        return switch (coordinate) {
            case "com.h2database:h2" -> H2;
            case "org.postgresql:postgresql" -> POSTGRESQL;
            case "com.mysql:mysql-connector-j", "mysql:mysql-connector-java" -> MYSQL;
            case "org.mariadb.jdbc:mariadb-java-client" -> MARIADB;
            case "com.microsoft.sqlserver:mssql-jdbc" -> SQLSERVER;
            default -> coordinate.matches("com\\.oracle(\\.database\\.jdbc)?:ojdbc\\d+([_-].+)?") ? ORACLE : null;
        };
    }

    private static boolean otherDriver(String coordinate) {
        String artifact = coordinate.substring(coordinate.indexOf(':') + 1);
        return !coordinate.startsWith("org.springframework")
                && (artifact.endsWith("-jdbc") || artifact.endsWith("-jdbc-driver")
                || Set.of("jdbc-driver", "hsqldb", "derby", "jtds", "ngdbc", "db2jcc", "db2jcc4", "jcc")
                        .contains(artifact));
    }

    String flyway(String source, String suffix, String schema) {
        String qualifier = schema == null ? "" : quote(schema) + ".";
        String target = qualifier + quote("flyway_schema_history" + suffix);
        return createTable(target, List.of(
                quote("installed_rank") + " " + integer + " NOT NULL PRIMARY KEY",
                quote("version") + " " + text(50),
                quote("description") + " " + text(200) + (this == SQLSERVER ? " NULL" : " NOT NULL"),
                quote("type") + " " + text(20) + " NOT NULL",
                quote("script") + " " + text(1000) + " NOT NULL",
                quote("checksum") + " " + integer,
                quote("installed_by") + " " + text(100) + " NOT NULL",
                quote("installed_on") + " " + timestamp + " DEFAULT " + now + " NOT NULL",
                quote("execution_time") + " " + integer + " NOT NULL",
                quote("success") + " " + bool + " NOT NULL"))
                + "INSERT INTO " + target + " SELECT * FROM " + qualifier + quote(source) + ";\n";
    }

    String liquibase(String source, String lockSource, String suffix, String schema, Map<String, String> movedPaths) {
        String qualifier = schema == null ? "" : liquibaseSource(schema) + ".";
        String target = qualifier + liquibaseName("databasechangelog" + suffix);
        String lockTarget = qualifier + liquibaseName("databasechangeloglock" + suffix);
        String date = switch (this) {
            case SQLSERVER -> "DATETIME2(3)";
            case MYSQL, MARIADB -> "DATETIME";
            default -> timestamp;
        };
        var changeTypes = List.of(text(255) + " NOT NULL", text(255) + " NOT NULL", text(255) + " NOT NULL",
                date + " NOT NULL", integer + " NOT NULL", text(10) + " NOT NULL", text(35), text(255), text(255),
                text(255), text(20), text(255), text(255), text(10));
        var lockTypes = List.of(integer + " NOT NULL PRIMARY KEY", bool + " NOT NULL", date, text(255));
        StringBuilder sql = new StringBuilder()
                .append(createTable(target, definitions(CHANGELOG_COLUMNS, changeTypes)))
                .append(createTable(lockTarget, definitions(LOCK_COLUMNS, lockTypes)))
                .append(copy(target, qualifier + liquibaseSource(source), CHANGELOG_COLUMNS))
                .append(copy(lockTarget, qualifier + liquibaseSource(lockSource), LOCK_COLUMNS));
        String file = liquibaseName("FILENAME");
        movedPaths.forEach((oldPath, newPath) -> {
            for (String prefix : List.of("", "classpath:")) {
                sql.append("UPDATE ").append(target).append(" SET ").append(file).append(" = ")
                        .append(literal(newPath)).append(" WHERE ").append(file).append(" = ")
                        .append(literal(prefix + oldPath)).append(";\n");
            }
        });
        return sql.toString();
    }

    private String copy(String target, String source, List<String> columns) {
        String names = columns.stream().map(this::liquibaseName).collect(Collectors.joining(", "));
        return "INSERT INTO " + target + " (" + names + ") SELECT " + names + " FROM " + source + ";\n";
    }

    private List<String> definitions(List<String> columns, List<String> types) {
        var definitions = new ArrayList<String>();
        for (int i = 0; i < columns.size(); i++) definitions.add(liquibaseName(columns.get(i)) + " " + types.get(i));
        return definitions;
    }

    private static String createTable(String table, List<String> definitions) {
        return "CREATE TABLE " + table + " (\n    " + String.join(",\n    ", definitions) + "\n);\n";
    }

    private static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private String liquibaseSource(String identifier) {
        boolean mixedCase = identifier.chars().anyMatch(Character::isLowerCase)
                && identifier.chars().anyMatch(Character::isUpperCase);
        if (this == POSTGRESQL && (mixedCase || identifier.contains("-") || Character.isDigit(identifier.charAt(0))
                || POSTGRESQL_RESERVED.contains(identifier.toUpperCase(Locale.ROOT)))) {
            return quote(identifier);
        }
        return liquibaseName(identifier);
    }

    private String liquibaseName(String identifier) {
        return quote(switch (this) {
            case H2, ORACLE -> identifier.toUpperCase(Locale.ROOT);
            case POSTGRESQL -> identifier.toLowerCase(Locale.ROOT);
            default -> identifier;
        });
    }

    private String quote(String identifier) {
        return opening + identifier.replace(closing, closing + closing) + closing;
    }

    private String text(int size) {
        return varchar + "(" + size + ")";
    }
}
