package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;

import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.TableOwnership.Claim;
import io.github.rey5137.topolith.spring.boot.internal.ModuleMigrationDataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Scope;
import liquibase.change.AbstractSQLChange;
import liquibase.change.core.CreateTableChange;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet.ExecType;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.integration.spring.SpringLiquibase;
import liquibase.integration.spring.SpringResourceAccessor;
import liquibase.parser.ChangeLogParserFactory;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.CoreMigrationType;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.migration.JavaMigration;
import org.flywaydb.core.internal.jdbc.JdbcConnectionFactory;
import org.flywaydb.core.internal.parser.ParsingContext;
import org.flywaydb.core.internal.resource.ResourceNameParser;
import org.flywaydb.core.internal.scanner.Scanner;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

final class MigrationOwnership {
    private static final String FLYWAY = "org.flywaydb.core.Flyway";
    static final String FLYWAY_INITIALIZER = "org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer";
    static final String LIQUIBASE = "liquibase.integration.spring.SpringLiquibase";
    static final String INITIALIZER_FLYWAY = "flyway";
    static final String LIQUIBASE_PARAMETERS = "parameters";
    private static final Pattern LIQUIBASE_PLACEHOLDER = placeholders("${", "}");
    private final ConfigurableApplicationContext context;
    private final Topology topology;
    private final BiConsumer<String, String> unresolved;
    private final BiConsumer<String, String> unreadable;
    private final Map<String, ?> flyway;
    private final Map<String, ?> liquibase;

    /**
     * Discovery reads only runners that already ran: it never creates a bean, so it never runs a migration, and a
     * runner it cannot read is reported to {@code unreadable} (runner, reason) instead of failing startup.
     */
    MigrationOwnership(ConfigurableApplicationContext context, Topology topology,
            BiConsumer<String, String> unresolved, BiConsumer<String, String> unreadable) {
        this.context = context;
        this.topology = topology;
        this.unresolved = unresolved;
        this.unreadable = unreadable;
        flyway = ClassUtils.isPresent(FLYWAY, context.getClassLoader())
                ? FlywayClaims.runners(context, unreadable) : Map.of();
        liquibase = ClassUtils.isPresent(LIQUIBASE, context.getClassLoader())
                ? initialized(context, SpringLiquibase.class) : Map.of();
    }

    boolean collect(String module, List<ModuleMigrationDataSource> generated,
            Map<String, DataSource> sources, List<Claim> claims) {
        Map<Object, String> runners = new LinkedHashMap<>();
        Stream.concat(flyway.entrySet().stream(), liquibase.entrySet().stream())
                .filter(entry -> module.equals(DataOwnershipSources.moduleOf(context, topology, entry.getKey())))
                .forEach(entry -> runners.putIfAbsent(entry.getValue(), entry.getKey()));
        generated.stream().map(ModuleMigrationDataSource::migrationRunner).filter(runner -> runner != null)
                .forEach(runner -> runners.putIfAbsent(runner, "module '" + module + "' migration runner"));
        runners.forEach((runner, name) -> {
            List<Claim> found = new ArrayList<>();
            try {
                if (ClassUtils.isPresent(FLYWAY, context.getClassLoader())) {
                    FlywayClaims.collect(runner, module, sources, found, unresolved);
                }
                if (ClassUtils.isPresent(LIQUIBASE, context.getClassLoader())) {
                    LiquibaseClaims.collect(runner, name, module, sources, found, unresolved, unreadable);
                }
                claims.addAll(found);
            } catch (Exception | LinkageError ex) {
                unreadable.accept(name, String.valueOf(ex));
            }
        });
        return !runners.isEmpty();
    }

    private static <T> Map<String, T> initialized(ConfigurableApplicationContext context, Class<T> type) {
        var factory = context.getBeanFactory();
        Map<String, T> beans = new TreeMap<>();
        for (String name : factory.getBeanNamesForType(type, true, false)) {
            // A lazy runner nothing referenced has not migrated; creating it here would run its migrations.
            Object bean = factory.getSingleton(name);
            if (type.isInstance(bean)) beans.put(name, type.cast(bean));
        }
        return beans;
    }

    private static boolean modulePath(String path, String module) {
        return ("/" + path.replace('\\', '/').replaceFirst("^classpath\\*?:", ""))
                .contains("/db/modules/" + module + "/");
    }

    private static Pattern placeholders(String prefix, String suffix) {
        return Pattern.compile(Pattern.quote(prefix) + ".+?" + Pattern.quote(suffix));
    }

    private static void collectClaim(Claim claim, Pattern placeholders, List<Claim> claims,
            BiConsumer<String, String> unresolved) {
        var name = claim.name();
        String qualified = Stream.of(name.catalog(), name.schema(), name.table())
                .filter(part -> !part.isEmpty()).collect(Collectors.joining("."));
        if (placeholders.matcher(qualified).find()) {
            unresolved.accept(claim.dataSource(), claim.source() + ": " + qualified);
        } else {
            claims.add(claim);
        }
    }

    // Swapped only by tests, to stand for a runner version that renamed the field.
    static BiFunction<Class<?>, String, Field> fields = ReflectionUtils::findField;

    /** A private field the runner exposes no accessor for, or {@code null} when this version lacks it. */
    static Field runnerField(Class<?> type, String name) {
        Field field = fields.apply(type, name);
        if (field != null) ReflectionUtils.makeAccessible(field);
        return field;
    }

    private static final class InitializerRunners {
        static void discover(ConfigurableApplicationContext context, Map<String, Flyway> runners,
                BiConsumer<String, String> unreadable) {
            Field field = runnerField(FlywayMigrationInitializer.class, INITIALIZER_FLYWAY);
            initialized(context, FlywayMigrationInitializer.class).forEach((name, initializer) -> {
                if (field != null && ReflectionUtils.getField(field, initializer) instanceof Flyway runner) {
                    runners.put(name, runner);
                } else {
                    unreadable.accept(name, "no readable " + FLYWAY_INITIALIZER + "." + INITIALIZER_FLYWAY);
                }
            });
        }
    }

    private static final class FlywayClaims {
        static Map<String, Flyway> runners(ConfigurableApplicationContext context,
                BiConsumer<String, String> unreadable) {
            var runners = new TreeMap<>(initialized(context, Flyway.class));
            if (ClassUtils.isPresent(FLYWAY_INITIALIZER, context.getClassLoader())) {
                InitializerRunners.discover(context, runners, unreadable);
            }
            return runners;
        }

        static void collect(Object runner, String module, Map<String, DataSource> sources, List<Claim> claims,
                BiConsumer<String, String> unresolved) {
            if (!(runner instanceof Flyway flyway)) return;
            var config = flyway.getConfiguration();
            String bean = DataOwnershipSources.name(sources, config.getDataSource());
            if (bean == null) return;
            String schema = config.getDefaultSchema();
            if (schema == null && config.getSchemas().length > 0) schema = config.getSchemas()[0];
            var locations = Arrays.stream(flyway.info().all())
                    .filter(info -> info.getType() == CoreMigrationType.SQL && info.getState().isApplied()
                            && !info.getState().isFailed())
                    .map(MigrationInfo::getPhysicalLocation).collect(Collectors.toSet());
            if (locations.isEmpty()) return;
            var provider = config.getResourceProvider();
            if (provider == null) provider = new Scanner<>(JavaMigration.class, config, config.getLocations());
            var placeholder = placeholders(config.getPlaceholderPrefix(), config.getPlaceholderSuffix());
            try (var connections = new JdbcConnectionFactory(config.getDataSource(), config, null);
                    var database = connections.getDatabaseType().createDatabase(config, connections, null)) {
                var parsing = new ParsingContext();
                parsing.populate(database, config);
                var names = new ResourceNameParser(config);
                var scripts = database.getDatabaseType().createSqlScriptFactory(config, parsing);
                for (var resource : provider.getResources("", config.getSqlMigrationSuffixes())) {
                    String path = resource.getAbsolutePathOnDisk();
                    if (!locations.contains(path) || !(modulePath(path, module)
                            || modulePath(resource.getAbsolutePath(), module))) continue;
                    parsing.updateFilenamePlaceholder(names.parse(resource.getFilename()), config);
                    var script = scripts.createSqlScript(resource, config.isMixed(), provider);
                    try (var statements = script.getSqlStatements()) {
                        while (statements.hasNext()) {
                            String sql = statements.next().getSql();
                            for (Claim claim : TableClaims.fromSql(bean, module, path, sql, schema, unresolved)) {
                                collectClaim(claim, placeholder, claims, unresolved);
                            }
                        }
                    }
                }
            }
        }
    }

    private static final class LiquibaseClaims {
        static void collect(Object runner, String name, String module, Map<String, DataSource> sources,
                List<Claim> claims, BiConsumer<String, String> unresolved, BiConsumer<String, String> unreadable)
                throws Exception {
            if (!(runner instanceof SpringLiquibase liquibase)) return;
            String bean = DataOwnershipSources.name(sources, liquibase.getDataSource());
            if (bean == null) return;
            try (var connection = liquibase.getDataSource().getConnection();
                    var accessor = new SpringResourceAccessor(liquibase.getResourceLoader())) {
                var database = DatabaseFactory.getInstance()
                        .findCorrectDatabaseImplementation(new JdbcConnection(connection));
                database.setDefaultSchemaName(liquibase.getDefaultSchema());
                database.setLiquibaseSchemaName(liquibase.getLiquibaseSchema());
                database.setDatabaseChangeLogTableName(liquibase.getDatabaseChangeLogTable());
                database.setDatabaseChangeLogLockTableName(liquibase.getDatabaseChangeLogLockTable());
                // Includes consult a scoped database by initializing its history. Only the read below needs it.
                Scope.child(Scope.Attr.resourceAccessor, accessor, () -> {
                    var history = database.getRanChangeSetList().stream()
                            .filter(ran -> ran.getExecType() == ExecType.EXECUTED
                                    || ran.getExecType() == ExecType.RERAN)
                            .toList();
                    var parameters = new ChangeLogParameters(database);
                    parameters.setContexts(new Contexts(liquibase.getContexts()));
                    parameters.setLabels(new LabelExpression(liquibase.getLabelFilter()));
                    Field field = runnerField(SpringLiquibase.class, LIQUIBASE_PARAMETERS);
                    if (field == null) {
                        unreadable.accept(name, "no readable " + LIQUIBASE + "." + LIQUIBASE_PARAMETERS
                                + "; changelog parameters not applied");
                    } else if (ReflectionUtils.getField(field, liquibase) instanceof Map<?, ?> configured) {
                        configured.forEach((key, value) -> parameters.set((String) key, value));
                    }
                    var parser = ChangeLogParserFactory.getInstance()
                            .getParser(liquibase.getChangeLog(), accessor);
                    var changelog = parser.parse(liquibase.getChangeLog(), parameters, accessor);
                    for (var changeSet : changelog.getChangeSets()) {
                        String path = changeSet.getChangeLog().getPhysicalFilePath();
                        if (!modulePath(path, module)) continue;
                        if (history.stream().noneMatch(ran -> ran.isSameAs(changeSet))) continue;
                        String source = path + "::" + changeSet.getId();
                        for (var change : changeSet.getChanges()) {
                            if (change instanceof CreateTableChange table) {
                                Claim claim = TableClaims.create(bean, module, source, table.getCatalogName(),
                                        table.getSchemaName(), table.getTableName(),
                                        database.getDefaultSchemaName());
                                collectClaim(claim, LIQUIBASE_PLACEHOLDER, claims, unresolved);
                            } else if (change instanceof AbstractSQLChange sql) {
                                String text = sql.getSql();
                                if (text == null) continue;
                                for (Claim claim : TableClaims.fromSql(bean, module, source, text,
                                        database.getDefaultSchemaName(), unresolved)) {
                                    collectClaim(claim, LIQUIBASE_PLACEHOLDER, claims, unresolved);
                                }
                            }
                        }
                    }
                });
            }
        }
    }
}
