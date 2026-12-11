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

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;

/** Shared R-TEST-07 SQL evidence validation for launchers, coordinators and report readers. */
@Incubating
public final class SqlHitEvidence {
    public static final String FILES = "sql-files";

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
        Path envelope = directory.resolve("manifest.json");
        Set<String> listed = paths(manifest, envelope);
        Map<String, String> claims = new TreeMap<>();
        if (!(manifest.get("participants") instanceof List<?> participants)) throw malformed(envelope);
        for (Object value : participants) {
            if (!(value instanceof Map<?, ?> participant)) throw malformed(envelope);
            String id = text(participant, "id", envelope);
            for (String name : paths(participant, envelope)) {
                if (claims.putIfAbsent(name, id) != null) throw malformed(directory.resolve(name));
            }
        }
        Map<Key, BigInteger> hits = new TreeMap<>(Key.ORDER);
        Map<String, Set<Key>> seen = new HashMap<>();
        if (Files.isDirectory(directory.resolve("sql"), LinkOption.NOFOLLOW_LINKS)) {
            claims.forEach((name, participant) -> {
                Path file = directory.resolve(name);
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    readFile(file, run, participant, seen.computeIfAbsent(participant, ignored -> new HashSet<>()),
                            hits);
                }
            });
        }
        if (!listed.equals(claims.keySet())) throw incomplete(envelope);
        verifyInventory(directory, listed);
        return hits;
    }

    private static Set<String> paths(Map<?, ?> envelope, Path file) {
        Set<String> paths = new TreeSet<>();
        if (!envelope.containsKey(FILES)) return paths;
        if (!(envelope.get(FILES) instanceof List<?> entries)) throw malformed(file);
        for (Object entry : entries) {
            if (!(entry instanceof String name) || !name.matches("sql/[^/\\\\]+\\.jsonl") || name.indexOf(0) >= 0) {
                throw malformed(file);
            }
            if (!paths.add(name)) throw malformed(file.getParent().resolve(name));
        }
        return paths;
    }

    private static void verifyInventory(Path directory, Set<String> listed) {
        Path sql = directory.resolve("sql");
        if (!Files.exists(sql, LinkOption.NOFOLLOW_LINKS) && listed.isEmpty()) return;
        if (!Files.isDirectory(sql, LinkOption.NOFOLLOW_LINKS)) throw incomplete(sql);
        try (var files = Files.list(sql)) {
            files.filter(path -> path.getFileName().toString().endsWith(".jsonl")).forEach(file -> {
                if (!listed.contains("sql/" + file.getFileName())) throw incomplete(file);
            });
        } catch (IOException failure) {
            throw incomplete(sql);
        }
        for (String name : listed) {
            Path file = directory.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw incomplete(file);
        }
    }

    private static void readFile(Path file, String run, String participant, Set<Key> seen, Map<Key, BigInteger> hits) {
        try {
            String contents = Files.readString(file);
            List<String> lines = contents.lines().toList();
            if (!contents.endsWith("\n") || lines.size() < 2) throw malformed(file);
            Map<?, ?> header = object(lines.getFirst(), file);
            if (!"sql-header".equals(header.get("type")) || !Long.valueOf(2).equals(header.get("format-version"))) {
                throw malformed(file);
            }
            String recordedRun = text(header, "run-id", file);
            String recordedParticipant = text(header, "participant-id", file);
            Map<Key, Long> rows = new HashMap<>();
            for (String line : lines.subList(1, lines.size())) {
                Map<?, ?> row = object(line, file);
                if (!"sql-hit".equals(row.get("type")) || !(row.get("single-data-source") instanceof Boolean single)
                        || !(row.get("count") instanceof Long count) || count <= 0) throw malformed(file);
                var key = new Key(text(row, "module", file), text(row, "data-source", file), text(row, "table", file),
                        text(row, "owner", file), text(row, "call-site", file), single);
                if (!Identity.validId(key.module()) || !Identity.validId(key.owner())
                        || key.module().equals(key.owner()) || !seen.add(key)) throw malformed(file);
                rows.put(key, count);
            }
            if (!run.equals(recordedRun) || !participant.equals(recordedParticipant)) throw incomplete(file);
            rows.forEach((key, count) -> hits.merge(key, BigInteger.valueOf(count), BigInteger::add));
        } catch (IOException | IllegalArgumentException failure) {
            throw malformed(file);
        }
    }

    private static Map<?, ?> object(String line, Path file) {
        if (RecordingFiles.parse(line) instanceof Map<?, ?> object) return object;
        throw malformed(file);
    }

    private static String text(Map<?, ?> object, String key, Path file) {
        if (object.get(key) instanceof String text && !text.isBlank()) return text;
        throw malformed(file);
    }

    private static TopolithException malformed(Path file) {
        return new TopolithException(new Diagnostic(TopolithCode.TL0083,
                "Malformed recording: " + file, "Rerun the recording."));
    }

    private static TopolithException incomplete(Path file) {
        return new TopolithException(new Diagnostic(TopolithCode.TL0084,
                "Incomplete or foreign recording: " + file, "Rerun the recording."));
    }
}
