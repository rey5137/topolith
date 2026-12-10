package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.tooling.AdoptionPom;
import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.AdoptionReport.Status;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

final class AdoptionMigrations {
    private static final String FLYWAY = "flyway";
    private static final String LIQUIBASE = "liquibase";
    private static final String FLYWAY_LOCATIONS = "spring.flyway.locations";
    private static final String LIQUIBASE_CHANGE_LOG = "spring.liquibase.change-log";
    private static final String FLYWAY_DEFAULT_SCHEMA = "spring.flyway.default-schema";
    private static final String FLYWAY_SCHEMAS = "spring.flyway.schemas";
    private static final String LIQUIBASE_SCHEMA = "spring.liquibase.liquibase-schema";
    private static final String LIQUIBASE_DEFAULT_SCHEMA = "spring.liquibase.default-schema";
    private static final Pattern PROFILE_FILE = Pattern.compile("(?:config/)?application-([^/]+)\\.(properties|ya?ml)");
    private static final Pattern SCRIPT = Pattern.compile("([VU]\\d.*__.+|R__.+)\\.sql");
    private static final Pattern MASTER = Pattern.compile("db\\.changelog-master\\.(yaml|yml|xml|json|sql)");
    private static final String COPY = "Run the history SQL once per existing database before the first deploy "
            + "with the move and before starting the module runner. A rerun fails if the new tables already exist.";

    record Result(Step step, AdoptionChecks.MigrationHistory history, int extraInputs,
                  List<AdoptionChecks.MigrationMove> moves, List<String> referencesNeedingEdits) { }

    private record Locations(List<String> paths, List<String> unresolved) { }

    private record HistorySchema(String key, Set<String> values) { }

    private AdoptionMigrations() { }

    static Result check(List<ClassPathModel.Resource> application, AdoptionPom pom, String id, String override,
                        Set<String> unreadable) throws IOException {
        Map<String, Set<String>> properties = new TreeMap<>();
        Map<String, Set<String>> base = new TreeMap<>();
        Map<String, Map<String, Set<String>>> profiles = new TreeMap<>();
        for (var resource : application) {
            if (!AdoptionConfiguration.applicationFile(resource.path())) continue;
            var profile = PROFILE_FILE.matcher(resource.path());
            var configuration = profile.matches()
                    ? profiles.computeIfAbsent(profile.group(1), ignored -> new TreeMap<>()) : base;
            AdoptionConfiguration.read(resource, unreadable).forEach((key, values) -> {
                properties.computeIfAbsent(key, ignored -> new TreeSet<>()).addAll(values);
                configuration.computeIfAbsent(key, ignored -> new TreeSet<>()).addAll(values);
            });
        }
        String destination = "db/modules/" + id;
        var resources = new TreeMap<String, List<ClassPathModel.Resource>>();
        for (var resource : application) {
            resources.computeIfAbsent(resource.path(), ignored -> new ArrayList<>()).add(resource);
        }
        var paths = resources.navigableKeySet();
        var flywayLocations = locations(properties, FLYWAY_LOCATIONS, "db/migration");
        var changeLogs = locations(properties, LIQUIBASE_CHANGE_LOG);
        var flywayOld = paths.stream().filter(path -> !inDirectory(path, destination) && script(path))
                .filter(path -> flywayLocations.paths().stream().anyMatch(location -> inDirectory(path, location)))
                .toList();
        var flywayMoved = paths.stream().filter(path -> inDirectory(path, destination) && script(path)).toList();
        boolean defaultChangeLog = !properties.containsKey(LIQUIBASE_CHANGE_LOG) && changeLogs.unresolved().isEmpty();
        var liquibaseOld = paths.stream().filter(path -> !inDirectory(path, destination))
                .filter(path -> defaultChangeLog ? directory(path).equals("db/changelog") && master(path)
                        : changeLogs.paths().contains(path)).toList();
        var liquibaseMoved = paths.stream().filter(path -> directory(path).equals(destination) && master(path))
                .toList();
        boolean flyway = !flywayOld.isEmpty() || !flywayMoved.isEmpty();
        boolean liquibase = !liquibaseOld.isEmpty() || !liquibaseMoved.isEmpty();
        boolean locationsKnown = flywayLocations.unresolved().isEmpty() && changeLogs.unresolved().isEmpty();
        if (!flyway && !liquibase && locationsKnown) {
            return new Result(AdoptionChecks.step(5, "Migrations", false, List.of()),
                    new AdoptionChecks.MigrationHistory(null, false, null, null), 0, List.of(), List.of());
        }

        var flywayTables = properties.getOrDefault("spring.flyway.table", Set.of("flyway_schema_history"));
        var changeTables = properties.getOrDefault("spring.liquibase.database-change-log-table",
                Set.of("databasechangelog"));
        var lockTables = properties.getOrDefault("spring.liquibase.database-change-log-lock-table",
                Set.of("databasechangeloglock"));
        List<Finding> findings = new ArrayList<>();
        describeUnresolvedLocations(findings, FLYWAY, FLYWAY_LOCATIONS, flywayLocations);
        describeUnresolvedLocations(findings, LIQUIBASE, LIQUIBASE_CHANGE_LOG, changeLogs);
        describe(findings, FLYWAY, flywayOld, flywayMoved, flywayTables, destination);
        describe(findings, LIQUIBASE, liquibaseOld, liquibaseMoved, changeTables, destination);
        describe(findings, LIQUIBASE, liquibaseOld, liquibaseMoved, lockTables, destination);

        var dialect = AdoptionHistorySql.dialect(pom, override);
        boolean flywayTableKnown = oneTable(flywayTables);
        boolean liquibaseTablesKnown = oneTable(changeTables) && oneTable(lockTables);
        if (dialect == null) {
            diagnose(findings, FLYWAY, flywayOld, flywayMoved, flywayTables, true);
            diagnose(findings, LIQUIBASE, liquibaseOld, liquibaseMoved, changeTables, true);
            diagnose(findings, LIQUIBASE, liquibaseOld, liquibaseMoved, lockTables, true);
        }
        if (!flywayTableKnown) diagnose(findings, FLYWAY, flywayOld, flywayMoved, flywayTables, false);
        if (!oneTable(changeTables)) diagnose(findings, LIQUIBASE, liquibaseOld, liquibaseMoved, changeTables, false);
        if (!oneTable(lockTables)) diagnose(findings, LIQUIBASE, liquibaseOld, liquibaseMoved, lockTables, false);
        boolean tablesKnown = (!flyway || flywayTableKnown) && (!liquibase || liquibaseTablesKnown);
        HistorySchema flywaySchema = flyway ? resolveSchema(findings, FLYWAY, base, profiles) : null;
        HistorySchema liquibaseSchema = liquibase ? resolveSchema(findings, LIQUIBASE, base, profiles) : null;
        boolean schemasKnown = (!flyway || flywaySchema != null) && (!liquibase || liquibaseSchema != null);
        boolean pending = !locationsKnown || !schemasKnown || dialect == null
                || !tablesKnown || !flywayOld.isEmpty() || !liquibaseOld.isEmpty();
        var step = new Step(5, "Migrations", pending ? Status.TODO : Status.DONE, findings);

        var scan = new MigrationScan(resources, unreadable);
        for (String path : flywayOld) scan.read(path);
        for (String path : flywayMoved) scan.read(path);
        var movedPaths = new TreeMap<String, String>();
        for (String old : liquibaseOld) {
            int extension = old.lastIndexOf('.');
            if (extension > old.lastIndexOf('/')) {
                String moved = destination + "/db.changelog-master" + old.substring(extension);
                scan.walk(old, old, moved, destination, false, movedPaths);
            } else {
                scan.read(old);
            }
        }
        var moves = new ArrayList<AdoptionChecks.MigrationMove>();
        for (String path : flywayOld) {
            String target = destination + "/" + fileName(path);
            addMoves(moves, resources, path, target, AdoptionChecks.MoveKind.FLYWAY_SCRIPT);
            addMoves(moves, resources, path + ".conf", target + ".conf", AdoptionChecks.MoveKind.FILE);
        }
        scan.plannedMoves.forEach((old, moved) -> addMoves(moves, resources, old, moved, AdoptionChecks.MoveKind.FILE));
        var existingPaths = new TreeMap<String, String>();
        for (String moved : liquibaseMoved) {
            var former = changeLogs.paths().stream().filter(path -> !inDirectory(path, destination)).toList();
            if (former.isEmpty()) former = List.of("db/changelog/" + fileName(moved));
            for (String old : former) scan.walk(moved, old, moved, destination, true, existingPaths);
        }
        existingPaths.forEach(movedPaths::putIfAbsent);
        var referencesNeedingEdits = List.copyOf(scan.referencesNeedingEdits);
        boolean hasMovedScripts = !flywayMoved.isEmpty() || !liquibaseMoved.isEmpty();
        if (!locationsKnown) moves.clear();
        if (!locationsKnown || !schemasKnown || dialect == null || !tablesKnown) {
            return new Result(step, new AdoptionChecks.MigrationHistory(null, hasMovedScripts, null, null),
                    scan.extraInputs, List.copyOf(moves), referencesNeedingEdits);
        }

        String suffix = "_" + id.replace('-', '_');
        String flywaySql = flyway
                ? dialect.flyway(flywayTables.iterator().next(), suffix, schemaName(flywaySchema.values())) : "";
        String liquibaseSql = "";
        String existingLiquibaseSql = "";
        if (liquibase) {
            String changeTable = changeTables.iterator().next();
            String lockTable = lockTables.iterator().next();
            String schema = schemaName(liquibaseSchema.values());
            liquibaseSql = dialect.liquibase(changeTable, lockTable, suffix, schema, movedPaths);
            if (!liquibaseMoved.isEmpty()) {
                existingLiquibaseSql = existingPaths.equals(movedPaths) ? liquibaseSql
                        : dialect.liquibase(changeTable, lockTable, suffix, schema, existingPaths);
            }
        }
        boolean liquibaseMovePlanned = liquibaseOld.stream().anyMatch(scan.plannedMoves::containsKey);
        String existingSql = (flywayMoved.isEmpty() ? "" : flywaySql) + existingLiquibaseSql;
        String appliedSql = flywaySql + (liquibaseMovePlanned ? liquibaseSql : existingLiquibaseSql);
        var history = new AdoptionChecks.MigrationHistory(flywaySql + liquibaseSql, hasMovedScripts,
                existingSql.isEmpty() ? null : existingSql, appliedSql.isEmpty() ? null : appliedSql);
        return new Result(step, history, scan.extraInputs, List.copyOf(moves), referencesNeedingEdits);
    }

    private static void addMoves(List<AdoptionChecks.MigrationMove> moves,
                                 Map<String, List<ClassPathModel.Resource>> resources, String source, String target,
                                 AdoptionChecks.MoveKind kind) {
        for (var resource : resources.getOrDefault(source, List.of())) {
            moves.add(new AdoptionChecks.MigrationMove(resource.entry(), source, target, kind));
        }
    }

    private static void diagnose(List<Finding> findings, String tool, List<String> oldPaths, List<String> movedPaths,
                                 Set<String> tables, boolean dialect) {
        String names = String.join(", ", tables.stream().filter(AdoptionMigrations::validTable).sorted().toList());
        Stream.concat(oldPaths.stream(), movedPaths.stream()).forEach(path -> findings.add(AdoptionChecks.finding(
                dialect ? "migration-dialect" : "migration-history-table",
                dialect ? "The history SQL dialect is undetermined."
                        : "The existing history table names are undetermined.",
                dialect ? "Set -Dtopolith.adopt.dialect to h2, postgresql, mysql, mariadb, sqlserver or oracle."
                        : "Resolve the history table names for the database before copying history.",
                "tool", tool, "path", path, "history-table", names)));
    }

    private static final class MigrationScan {
        private final Map<String, List<ClassPathModel.Resource>> resources;
        private final Set<String> unreadable;
        private final Map<String, List<MigrationTables.Reference>> references = new TreeMap<>();
        private final Map<String, String> plannedMoves = new TreeMap<>();
        private final Set<String> referencesNeedingEdits = new TreeSet<>();
        private int extraInputs;

        private MigrationScan(Map<String, List<ClassPathModel.Resource>> resources, Set<String> unreadable) {
            this.resources = resources;
            this.unreadable = unreadable;
        }

        private List<MigrationTables.Reference> read(String path) {
            return references.computeIfAbsent(path, key -> {
                List<MigrationTables.Reference> found = new ArrayList<>();
                for (var resource : resources.getOrDefault(key, List.of())) {
                    if (!ClassPathModel.migration(key)) extraInputs++;
                    try {
                        var migration = new ClassPathModel.Migration(resource.source(), key, null,
                                new String(resource.bytes(), StandardCharsets.UTF_8));
                        List<MigrationTables.Reference> parsed = new ArrayList<>();
                        if (MigrationTables.read(migration, parsed).isPresent()) found.addAll(parsed);
                        else unreadable.add(key);
                    } catch (IOException unavailable) {
                        unreadable.add(key);
                    }
                }
                return found.stream().distinct().toList();
            });
        }

        private void walk(String path, String old, String moved, String destination, boolean alreadyMoved,
                          Map<String, String> rewrites) {
            var pending = new ArrayDeque<Changelog>();
            var visited = new HashSet<String>();
            String oldDirectory = directory(old);
            if (!alreadyMoved && !planMove(old, moved)) {
                referencesNeedingEdits.add(old + " → conflicting changelog destinations");
            }
            pending.add(new Changelog(path, old, moved));
            while (!pending.isEmpty()) {
                var entry = pending.removeFirst();
                if (!visited.add(entry.path())) continue;
                if (!entry.old().equals(entry.moved())) rewrites.putIfAbsent(entry.old(), entry.moved());
                for (var reference : read(entry.path())) {
                    if (reference.path().contains("${")) {
                        needsEdit(entry, reference, reference.path());
                        continue;
                    }
                    String target = resolveReference(entry.path(), reference);
                    if (target.isEmpty()) continue;
                    var matches = reference.directory()
                            ? resources.keySet().stream().filter(candidate -> inDirectory(candidate, target))
                                    .filter(ClassPathModel::migrationFormat).toList()
                            : resources.containsKey(target) ? List.of(target) : List.<String>of();
                    for (String child : matches) {
                        if (alreadyMoved) {
                            if (!plannedMoves.getOrDefault(child, child).equals(child)) {
                                needsEdit(entry, reference, target);
                            }
                            if (reference.changelog() && inDirectory(child, destination)) {
                                String relative = child.substring(destination.length() + 1);
                                pending.add(new Changelog(child, under(oldDirectory, relative), child));
                            }
                        } else {
                            String relative = inDirectory(child, oldDirectory)
                                    ? child.substring(oldDirectory.length() + 1) : child;
                            String relocated = under(destination, relative);
                            String movedTarget = resolveReference(entry.moved(), reference);
                            String referenced = reference.directory() && child.startsWith(target + "/")
                                    ? under(movedTarget, child.substring(target.length() + 1)) : movedTarget;
                            if (!planMove(child, relocated) || !relocated.equals(referenced)) {
                                needsEdit(entry, reference, target);
                            }
                            if (reference.changelog()) pending.add(new Changelog(child, child, relocated));
                        }
                    }
                }
            }
        }

        private boolean planMove(String source, String target) {
            String previous = plannedMoves.putIfAbsent(source, target);
            return previous == null || previous.equals(target);
        }

        private void needsEdit(Changelog entry, MigrationTables.Reference reference, String target) {
            referencesNeedingEdits.add(entry.path() + " → " + reference.kind() + " " + target);
        }

        private record Changelog(String path, String old, String moved) { }
    }

    private static String resolveReference(String parent, MigrationTables.Reference reference) {
        String value = reference.path();
        if (!reference.relative() || value.startsWith("classpath:")) return classPath(value);
        if (value.startsWith("/") || value.contains(":") || value.contains("\\")) return "";
        try {
            return classPath(Path.of(under(directory(parent), value)).normalize().toString());
        } catch (InvalidPathException malformed) {
            return "";
        }
    }

    private static String under(String directory, String path) {
        return directory.isEmpty() ? path : directory + "/" + path;
    }

    private static void describe(List<Finding> findings, String tool, List<String> oldPaths, List<String> movedPaths,
                                 Set<String> tables, String destination) {
        for (String path : oldPaths) describe(findings, tool, path, tables, "Move under " + destination + ". " + COPY);
        for (String path : movedPaths) describe(findings, tool, path, tables, COPY);
    }

    private static void describe(List<Finding> findings, String tool, String path, Set<String> tables, String fix) {
        for (String table : tables.stream().filter(AdoptionMigrations::validTable).sorted().toList()) {
            findings.add(AdoptionChecks.finding("migration-history", "Copy the existing " + tool + " history.", fix,
                    "tool", tool, "path", path, "history-table", table));
        }
    }

    private static boolean oneTable(Set<String> tables) {
        return tables.size() == 1 && validTable(tables.iterator().next());
    }

    private static boolean validTable(String table) {
        return !table.isBlank() && table.chars().noneMatch(Character::isISOControl)
                && !table.contains("/") && !table.contains("\\") && !table.contains(":") && !table.contains("$");
    }

    private static Locations locations(Map<String, Set<String>> properties, String key, String... defaults) {
        var values = properties.entrySet().stream().filter(entry -> entry.getKey().equals(key)
                || entry.getKey().startsWith(key + "[")).flatMap(entry -> entry.getValue().stream()).toList();
        if (values.isEmpty()) return new Locations(List.of(defaults), List.of());
        var unresolved = values.stream().filter(value -> value.contains("${")).distinct().sorted().toList();
        var paths = values.stream().filter(value -> !value.contains("${"))
                .flatMap(value -> Arrays.stream(value.split(","))).map(String::strip)
                .map(AdoptionMigrations::classPath).filter(path -> !path.isEmpty()).distinct().sorted().toList();
        return new Locations(paths, unresolved);
    }

    private static void describeUnresolvedLocations(List<Finding> findings, String tool, String key,
                                                    Locations locations) {
        for (String location : locations.unresolved()) {
            findings.add(AdoptionChecks.finding("migration-location", "Unresolved migration location " + location + ".",
                    "Resolve the migration location before moving the migrations or copying history.",
                    "tool", tool, "property", key, "location", location));
        }
    }

    private static HistorySchema resolveSchema(List<Finding> findings, String tool, Map<String, Set<String>> base,
                                               Map<String, Map<String, Set<String>>> profiles) {
        var schema = historySchema(tool, base);
        if (schema.values() != null && !oneTable(schema.values())) {
            undeterminedSchema(findings, tool, schema.key());
            return null;
        }
        for (var profile : profiles.values()) {
            var effective = new TreeMap<>(base);
            if (tool.equals(FLYWAY) && profile.keySet().stream().anyMatch(AdoptionMigrations::flywaySchemasKey)) {
                effective.keySet().removeIf(AdoptionMigrations::flywaySchemasKey);
            }
            effective.putAll(profile);
            var configured = historySchema(tool, effective);
            if (!Objects.equals(schema.values(), configured.values())) {
                undeterminedSchema(findings, tool, configured.key());
                return null;
            }
        }
        return schema;
    }

    private static HistorySchema historySchema(String tool, Map<String, Set<String>> properties) {
        if (tool.equals(FLYWAY)) {
            return properties.containsKey(FLYWAY_DEFAULT_SCHEMA)
                    ? new HistorySchema(FLYWAY_DEFAULT_SCHEMA, properties.get(FLYWAY_DEFAULT_SCHEMA))
                    : new HistorySchema(FLYWAY_SCHEMAS, firstFlywaySchemas(properties));
        }
        String key = properties.containsKey(LIQUIBASE_SCHEMA) ? LIQUIBASE_SCHEMA : LIQUIBASE_DEFAULT_SCHEMA;
        return new HistorySchema(key, properties.get(key));
    }

    private static boolean flywaySchemasKey(String key) {
        return key.equals(FLYWAY_SCHEMAS) || key.startsWith(FLYWAY_SCHEMAS + "[");
    }

    private static Set<String> firstFlywaySchemas(Map<String, Set<String>> properties) {
        var first = new TreeSet<>(properties.getOrDefault(FLYWAY_SCHEMAS + "[0]", Set.of()));
        properties.getOrDefault(FLYWAY_SCHEMAS, Set.of()).stream()
                .map(value -> value.split(",", 2)[0].strip()).forEach(first::add);
        if (first.isEmpty() && properties.keySet().stream().noneMatch(AdoptionMigrations::flywaySchemasKey)) {
            return null;
        }
        return first;
    }

    private static void undeterminedSchema(List<Finding> findings, String tool, String key) {
        findings.add(AdoptionChecks.finding("migration-history-schema", "The history schema from " + key
                + " is undetermined.", "Resolve the history schema for the database before copying history.",
                "tool", tool, "property", key));
    }

    private static String schemaName(Set<String> schemas) {
        return schemas == null ? null : schemas.iterator().next();
    }

    private static String classPath(String value) {
        if (value.startsWith("classpath:")) value = value.substring("classpath:".length()).replaceFirst("^/+", "");
        if (value.contains(":") || value.startsWith("/") || value.contains("..") || value.contains("\\")) return "";
        return value.replaceFirst("/+$", "");
    }

    private static boolean inDirectory(String path, String location) {
        if (path.startsWith(location + "/")) return true;
        if (location.indexOf('*') < 0 && location.indexOf('?') < 0) return false;
        try {
            return FileSystems.getDefault().getPathMatcher("glob:" + location + "/**").matches(Path.of(path));
        } catch (PatternSyntaxException | InvalidPathException malformed) {
            return false;
        }
    }

    private static boolean script(String path) {
        return SCRIPT.matcher(fileName(path)).matches();
    }

    private static boolean master(String path) {
        return MASTER.matcher(fileName(path)).matches();
    }

    private static String directory(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
