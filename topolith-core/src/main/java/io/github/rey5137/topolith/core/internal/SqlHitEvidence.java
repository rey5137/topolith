package io.github.rey5137.topolith.core.internal;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

/** Shared R-TEST-07 SQL evidence validation for launchers, coordinators and report readers. */
@Incubating
public final class SqlHitEvidence {
    public static final String FILES = "sql-files";
    private static final String MANIFEST = "manifest.json";
    private static final Pattern SQL_FILE = Pattern.compile("sql/[^/\\\\]+\\.jsonl");

    private SqlHitEvidence() { }

    @Incubating
    public record Key(String module, String dataSource, String table, String owner, String callSite,
                      boolean singleDataSource) {
        public static final Comparator<Key> ORDER = Comparator.comparing(Key::module).thenComparing(Key::dataSource)
                .thenComparing(Key::table).thenComparing(Key::owner).thenComparing(Key::callSite)
                .thenComparing(Key::singleDataSource);
    }

    public static String format(String run, String participant, Map<Key, Long> hits) {
        var text = new StringBuilder(RecordingFiles.encode(Map.of("type", "sql-header", "format-version", 2,
                "run-id", run, "participant-id", participant))).append('\n');
        hits.entrySet().stream().sorted(Map.Entry.comparingByKey(Key.ORDER)).forEach(entry -> {
            Key key = entry.getKey();
            text.append(RecordingFiles.encode(Map.of("type", "sql-hit", "module", key.module(),
                    "data-source", key.dataSource(), "table", key.table(), "owner", key.owner(),
                    "call-site", key.callSite(), "single-data-source", key.singleDataSource(),
                    "count", entry.getValue()))).append('\n');
        });
        return text.toString();
    }

    /** Validates claims and reads exactly the sidecars named by the manifest. */
    public static Map<Key, BigInteger> read(Path directory, String run, Map<?, ?> manifest) {
        Set<String> listed = paths(manifest, run);
        Map<String, String> claims = new TreeMap<>();
        if (!(manifest.get("participants") instanceof List<?> participants)) throw malformed(run, MANIFEST);
        for (Object value : participants) {
            if (!(value instanceof Map<?, ?> participant)) throw malformed(run, MANIFEST);
            String id = text(participant, "id", run, MANIFEST);
            for (String name : paths(participant, run)) {
                if (claims.putIfAbsent(name, id) != null) throw malformed(run, name);
            }
        }
        Map<Key, BigInteger> hits = new TreeMap<>(Key.ORDER);
        Map<String, Set<Key>> seen = new HashMap<>();
        if (Files.isDirectory(directory.resolve("sql"), LinkOption.NOFOLLOW_LINKS)) {
            claims.forEach((name, participant) -> {
                Path file = directory.resolve(name);
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    readFile(file, run, name, participant,
                            seen.computeIfAbsent(participant, ignored -> new HashSet<>()), hits);
                }
            });
        }
        if (!listed.equals(claims.keySet())) throw incomplete(run, MANIFEST);
        verifyInventory(directory, run, listed);
        return hits;
    }

    private static Set<String> paths(Map<?, ?> envelope, String run) {
        Set<String> paths = new TreeSet<>();
        if (!envelope.containsKey(FILES)) return paths;
        if (!(envelope.get(FILES) instanceof List<?> entries)) throw malformed(run, MANIFEST);
        for (Object entry : entries) {
            if (!(entry instanceof String name) || !SQL_FILE.matcher(name).matches() || name.indexOf(0) >= 0) {
                throw malformed(run, MANIFEST);
            }
            if (!paths.add(name)) throw malformed(run, name);
        }
        return paths;
    }

    private static void verifyInventory(Path directory, String run, Set<String> listed) {
        Path sql = directory.resolve("sql");
        if (!Files.exists(sql, LinkOption.NOFOLLOW_LINKS) && listed.isEmpty()) return;
        if (!Files.isDirectory(sql, LinkOption.NOFOLLOW_LINKS)) throw incomplete(run, "sql");
        try (var files = Files.list(sql)) {
            files.filter(path -> path.getFileName().toString().endsWith(".jsonl")).forEach(file -> {
                String name = "sql/" + file.getFileName();
                if (!listed.contains(name)) throw incomplete(run, name);
            });
        } catch (IOException failure) {
            throw incomplete(run, "sql");
        }
        for (String name : listed) {
            Path file = directory.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw incomplete(run, name);
        }
    }

    private static void readFile(Path file, String run, String name, String participant, Set<Key> seen,
            Map<Key, BigInteger> hits) {
        try {
            String contents = Files.readString(file);
            List<String> lines = contents.lines().toList();
            if (!contents.endsWith("\n") || lines.size() < 2) throw malformed(run, name);
            Map<?, ?> header = object(lines.getFirst(), run, name);
            if (!"sql-header".equals(header.get("type")) || !Long.valueOf(2).equals(header.get("format-version"))) {
                throw malformed(run, name);
            }
            String recordedRun = text(header, "run-id", run, name);
            String recordedParticipant = text(header, "participant-id", run, name);
            Map<Key, Long> rows = new HashMap<>();
            for (String line : lines.subList(1, lines.size())) {
                Map<?, ?> row = object(line, run, name);
                if (!"sql-hit".equals(row.get("type")) || !(row.get("single-data-source") instanceof Boolean single)
                        || !(row.get("count") instanceof Long count) || count <= 0) throw malformed(run, name);
                var key = new Key(text(row, "module", run, name), text(row, "data-source", run, name),
                        text(row, "table", run, name), text(row, "owner", run, name),
                        text(row, "call-site", run, name), single);
                if (!Identity.validId(key.module()) || !Identity.validId(key.owner())
                        || key.module().equals(key.owner()) || !seen.add(key)) throw malformed(run, name);
                rows.put(key, count);
            }
            if (!run.equals(recordedRun) || !participant.equals(recordedParticipant)) throw incomplete(run, name);
            rows.forEach((key, count) -> hits.merge(key, BigInteger.valueOf(count), BigInteger::add));
        } catch (IOException | IllegalArgumentException failure) {
            throw malformed(run, name);
        }
    }

    private static Map<?, ?> object(String line, String run, String name) {
        if (RecordingFiles.parse(line) instanceof Map<?, ?> object) return object;
        throw malformed(run, name);
    }

    private static String text(Map<?, ?> object, String key, String run, String name) {
        if (object.get(key) instanceof String text && !text.isBlank()) return text;
        throw malformed(run, name);
    }

    private static TopolithException malformed(String run, String name) {
        return new TopolithException(RecordingFiles.runDiagnostic(TopolithCode.TL0083, "Malformed recording",
                run, name, "Rerun the recording."));
    }

    private static TopolithException incomplete(String run, String name) {
        return new TopolithException(RecordingFiles.runDiagnostic(TopolithCode.TL0084,
                "Incomplete or foreign recording", run, name, "Rerun the recording."));
    }
}
