package io.github.rey5137.topolith.tooling.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Recording;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import io.github.rey5137.topolith.tooling.internal.StrictJson.Node;

/** Reads and attributes the R-TEST-07 test-only recording format. */
@Incubating
public final class RecordedEvidence {
    private record Key(String test, String caller, String callee, String contract, String method) { }
    private record Nested(List<String> chain, long count) { }
    private record Row(Key key, long count, long transaction, Map<Long, Long> roots, List<Nested> nested) { }
    private record Chat(String test, String callee, String contract, String method) { }
    private record Site(String caller, String callee, String contract, String method, String origin) { }
    public record Result(int files, int tests, List<String> unreadable, List<Finding> findings, Recording recording) {
        public Result(int files, int tests, List<String> unreadable, List<Finding> findings) {
            this(files, tests, unreadable, findings,
                    new Recording(null, null, "not-requested", "unknown", "unknown", "unknown", List.of(), null));
        }
    }

    private RecordedEvidence() { }

    public static Result read(Path directory, String module, int threshold, ClassPathModel model, CallSiteIndex index)
            throws IOException {
        return read(directory, module, threshold, model, index, Set.of());
    }

    public static Result read(Path directory, String module, int threshold, ClassPathModel model,
                              CallSiteIndex index, Set<String> colocatedPeers) throws IOException {
        if (directory == null) return new Result(0, 0, List.of(), List.of());
        if (!Files.exists(directory)) {
            return new Result(0, 0, List.of(), List.of(),
                    new Recording(1, null, "unknown", "unknown", "unknown", "unknown", List.of(), null));
        }
        List<Path> files;
        try (var paths = Files.list(directory)) {
            files = paths.filter(path -> path.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
        Result result = readFiles(files, null, module, threshold, model, index, colocatedPeers);
        return new Result(result.files(), result.tests(), result.unreadable(), result.findings(),
                new Recording(1, null, "unknown", "unknown", "unknown", "unknown", List.of(), null));
    }

    private static Result readFiles(List<Path> files, String runId, String module, int threshold,
                                    ClassPathModel model, CallSiteIndex index, Set<String> colocatedPeers) {
        List<Row> rows = new ArrayList<>();
        Set<Key> keys = new HashSet<>();
        List<String> unreadable = new ArrayList<>();
        for (Path file : files) {
            String name = file.getFileName().toString();
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                if (!content.isEmpty() && !content.endsWith("\n")) throw new IllegalArgumentException();
                List<Row> parsed = new ArrayList<>();
                Set<Key> fileKeys = new HashSet<>();
                List<String> lines = content.lines().toList();
                if (runId != null) {
                    if (lines.size() < 2) throw new IllegalArgumentException();
                    Node header = StrictJson.parse(lines.getFirst());
                    if (!runId.equals(string(header, "run-id"))) throw incomplete(runId, name);
                    if (!"header".equals(string(header, "type")) || number(header, "format-version", 2) != 2
                            || !(string(header, "test-class") + ".jsonl").equals(name)) {
                        throw new IllegalArgumentException();
                    }
                    Node audit = StrictJson.parse(lines.getLast());
                    if (!runId.equals(string(audit, "run-id"))) throw incomplete(runId, name);
                    if (!"audit".equals(string(audit, "type"))) {
                        throw new IllegalArgumentException();
                    }
                    status(audit, runId, name);
                    lines = lines.subList(1, lines.size() - 1);
                }
                for (String line : lines) {
                    Node node = StrictJson.parse(line);
                    if (runId != null && !"call".equals(string(node, "type"))) {
                        throw new IllegalArgumentException();
                    }
                    Row row = parse(node, name);
                    if (keys.contains(row.key()) || !fileKeys.add(row.key())) throw new IllegalArgumentException();
                    parsed.add(row);
                }
                keys.addAll(fileKeys);
                rows.addAll(parsed);
            } catch (TopolithException e) {
                throw e;
            } catch (RuntimeException | IOException e) {
                unreadable.add("calls/" + name);
            }
        }
        int tests = (int) rows.stream().map(row -> row.key().test()).distinct().count();
        List<Site> sites = sites(model, index);
        List<Finding> findings = findings(rows, module, threshold, sites, colocatedPeers);
        return new Result(files.size(), tests, List.copyOf(unreadable), findings);
    }

    /** Reads only the files explicitly owned by a completed recording run. */
    public static Result readRun(Path root, String id, String module, int threshold,
                                 ClassPathModel model, CallSiteIndex index) throws IOException {
        return readRun(root, id, module, threshold, model, index, Set.of());
    }

    public static Result readRun(Path root, String id, String module, int threshold,
                                 ClassPathModel model, CallSiteIndex index, Set<String> colocatedPeers)
            throws IOException {
        if (id.isBlank() || id.contains("/") || id.contains("\\") || id.equals(".") || id.equals("..")) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0084,
                    "Recording coverage unavailable: Invalid recording run id",
                    "Complete and finalize the recording run."));
        }
        Path directory = root.resolve("runs").resolve(id);
        Path claim = directory.resolve("claim.json");
        Path manifest = directory.resolve("manifest.json");
        if (!Files.isRegularFile(claim)) throw incomplete(id, "claim.json");
        if (!Files.isRegularFile(manifest)) throw incomplete(id, "manifest.json");
        try {
            Node owner;
            try {
                owner = StrictJson.parse(Files.readString(claim));
                if (number(owner, "format-version", 2) != 2) throw new IllegalArgumentException();
                string(owner, "run-id");
            } catch (RuntimeException | IOException e) {
                throw malformed(id, "claim.json");
            }
            String manifestText = Files.readString(manifest);
            Node envelope = StrictJson.parse(manifestText);
            if (number(envelope, "format-version", 2) != 2) {
                throw new IllegalArgumentException();
            }
            if (!id.equals(string(owner, "run-id"))) throw incomplete(id, "claim.json");
            if (!id.equals(string(envelope, "run-id"))) throw incomplete(id, "manifest.json");
            status(envelope, id, "manifest.json");
            String scope = string(envelope, "coverage-scope");
            if (!scope.equals("launcher-session") && !scope.equals("maven-executions")) {
                throw new IllegalArgumentException();
            }
            Set<String> names = strings(envelope.get("files"));
            Set<String> participantFiles = new TreeSet<>();
            Set<String> participantIds = new TreeSet<>();
            Node participants = envelope.get("participants");
            if (participants == null || !participants.isArray()) throw new IllegalArgumentException();
            for (Node participant : participants) {
                if (!participantIds.add(string(participant, "id"))) throw new IllegalArgumentException();
                status(participant, id, "manifest.json");
                for (String name : strings(participant.get("files"))) {
                    if (!participantFiles.add(name)) throw new IllegalArgumentException();
                }
            }
            if (scope.equals("launcher-session") && (envelope.get("expected-classes") == null
                    || !envelope.get("expected-classes").isNull())) throw new IllegalArgumentException();
            Set<String> expected = scope.equals("maven-executions")
                    ? strings(envelope.get("expected-classes")) : null;
            if (envelope.get("contexts") == null || !envelope.get("contexts").isArray()) {
                throw new IllegalArgumentException();
            }
            List<Path> files = new ArrayList<>();
            String missing = null;
            Set<String> classClaims = new TreeSet<>(names);
            classClaims.addAll(participantFiles);
            for (String name : classClaims) {
                if (!name.endsWith(".jsonl") || name.contains("/") || name.contains("\\")) {
                    throw new IllegalArgumentException();
                }
                Path file = directory.resolve(name);
                if (Files.isRegularFile(file)) files.add(file);
                else if (missing == null) missing = name;
            }
            Result result = readFiles(files, id, module, threshold, model, index, colocatedPeers);
            if (!result.unreadable().isEmpty()) {
                throw new TopolithException(result.unreadable().stream()
                        .map(name -> malformedDiagnostic(id, name.substring("calls/".length()))).toList());
            }
            Recording recording = V2Audit.read(id, scope, manifest, files);
            var hits = SqlHitEvidence.read(directory, id, (Map<?, ?>) RecordingFiles.parse(manifestText));
            if (participantIds.isEmpty() || !names.equals(participantFiles)) throw incomplete(id, "manifest.json");
            if (missing != null) throw incomplete(id, missing);
            try (var paths = Files.list(directory)) {
                Set<String> actual = new TreeSet<>();
                paths.filter(path -> path.getFileName().toString().endsWith(".jsonl"))
                        .forEach(path -> actual.add(path.getFileName().toString()));
                for (String name : actual) {
                    if (!names.contains(name)) throw incomplete(id, name);
                }
                for (String name : names) {
                    if (!actual.contains(name)) throw incomplete(id, name);
                }
            }
            if (expected != null) {
                Set<String> actual = new TreeSet<>();
                for (String name : names) actual.add(name.substring(0, name.length() - 6));
                if (!expected.equals(actual)) {
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0084,
                            "Recording class inventory mismatch: calls/runs/" + id, "Rerun the recording."));
                }
            }
            var findings = new ArrayList<>(result.findings());
            findings.addAll(BlockerFindings.recordedTables(model, module, colocatedPeers, hits));
            return new Result(result.files(), result.tests(), result.unreadable(), findings, recording);
        } catch (TopolithException e) {
            throw e;
        } catch (RuntimeException | IOException e) {
            throw malformed(id, "manifest.json");
        }
    }

    private static Diagnostic malformedDiagnostic(String id, String name) {
        return RecordingFiles.runDiagnostic(TopolithCode.TL0083, "Malformed recording", id, name,
                "Repair or regenerate the recording.");
    }

    private static TopolithException malformed(String id, String name) {
        return new TopolithException(malformedDiagnostic(id, name));
    }

    private static void status(Node node, String id, String name) {
        String status = string(node, "status");
        if (!Set.of("open", "complete", "failed").contains(status)) throw new IllegalArgumentException();
        if (!status.equals("complete")) throw incomplete(id, name);
    }

    private static Set<String> strings(Node array) {
        if (array == null || !array.isArray()) throw new IllegalArgumentException();
        Set<String> values = new TreeSet<>();
        String previous = null;
        for (Node value : array) {
            if (!value.isTextual() || value.asText().isBlank() || !values.add(value.asText())) {
                throw new IllegalArgumentException();
            }
            if (previous != null && previous.compareTo(value.asText()) >= 0) throw new IllegalArgumentException();
            previous = value.asText();
        }
        return values;
    }

    private static TopolithException incomplete(String id, String name) {
        return new TopolithException(RecordingFiles.runDiagnostic(TopolithCode.TL0084,
                "Recording coverage unavailable", id, name, "Complete and finalize the recording run."));
    }

    private static Row parse(String line, String filename) {
        if (line.isBlank()) throw new IllegalArgumentException();
        return parse(StrictJson.parse(line), filename);
    }

    private static Row parse(Node node, String filename) {
        if (!node.isObject()) throw new IllegalArgumentException();
        Key key = new Key(string(node, "test"), string(node, "caller"), string(node, "callee"),
                string(node, "contract"), string(node, "method"));
        // A Kotlin backtick method name may contain '#'; binary class names cannot.
        String stem = filename.endsWith(".jsonl") ? filename.substring(0, filename.length() - 6) : null;
        if (stem == null || stem.isEmpty() || !key.test().startsWith(stem + "#")
                || key.test().length() <= stem.length() + 1) {
            throw new IllegalArgumentException("test class must match filename");
        }
        long count = number(node, "count", 1);
        long largest = number(node, "largest-per-root", 1);
        long transaction = number(node, "in-transaction", 0);
        if (transaction > count) throw new IllegalArgumentException();
        Map<Long, Long> roots = new LinkedHashMap<>();
        Node rootArray = node.get("roots");
        if (rootArray == null || !rootArray.isArray()) throw new IllegalArgumentException();
        for (Node root : rootArray) {
            long ordinal = number(root, "root", 0);
            if (roots.putIfAbsent(ordinal, number(root, "count", 1)) != null) throw new IllegalArgumentException();
        }
        long rootSum = 0;
        for (long value : roots.values()) rootSum = Math.addExact(rootSum, value);
        if (rootSum != count
                || roots.values().stream().mapToLong(Long::longValue).max().orElse(0) != largest) {
            throw new IllegalArgumentException();
        }
        Node nestedArray = node.get("nested");
        if (nestedArray == null || !nestedArray.isArray()) throw new IllegalArgumentException();
        List<Nested> nested = new ArrayList<>();
        Set<List<String>> chains = new HashSet<>();
        for (Node entry : nestedArray) {
            Node array = entry.get("chain");
            if (array == null || !array.isArray()) throw new IllegalArgumentException();
            List<String> chain = new ArrayList<>();
            for (Node part : array) {
                if (!part.isTextual() || part.asText().isBlank()) throw new IllegalArgumentException();
                chain.add(part.asText());
            }
            long occurrences = number(entry, "count", 1);
            if (chain.size() < 3 || !chain.getFirst().equals(key.callee())
                    || !chain.getLast().equals(key.callee()) || !chain.get(chain.size() - 2).equals(key.caller())
                    || occurrences > count || !chains.add(chain)) throw new IllegalArgumentException();
            nested.add(new Nested(List.copyOf(chain), occurrences));
        }
        return new Row(key, count, transaction, roots, nested);
    }

    private static String string(Node node, String name) {
        Node value = node.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) throw new IllegalArgumentException();
        return value.asText();
    }

    private static long number(Node node, String name, long minimum) {
        if (node == null || !node.isObject()) throw new IllegalArgumentException();
        Node value = node.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < minimum) {
            throw new IllegalArgumentException();
        }
        return value.asLong();
    }

    private static List<Site> sites(ClassPathModel model, CallSiteIndex index) {
        List<Site> sites = new ArrayList<>();
        for (var type : index.classes()) {
            for (var call : type.calls()) addSite(sites, model, call.origin(), call.target());
            for (var call : type.dynamic()) {
                if (call.implementation() != null) addSite(sites, model, call.origin(), call.implementation());
            }
        }
        return sites;
    }

    private static void addSite(List<Site> sites, ClassPathModel model, CallSiteIndex.Method origin,
                                CallSiteIndex.Method target) {
        String caller = model.modules().stream()
                .filter(m -> origin.owner().startsWith(m.packageName().replace('.', '/') + "/"))
                .map(m -> m.id()).findFirst().orElse("_host");
        String pkg = target.owner().contains("/")
                ? target.owner().substring(0, target.owner().lastIndexOf('/')).replace('/', '.') : "";
        Set<String> providers = new HashSet<>();
        model.modules().stream().map(m -> m.api()).filter(api -> api.apiPackages().contains(pkg))
                .map(api -> api.id()).forEach(providers::add);
        model.apis().stream().filter(api -> api.apiPackages().contains(pkg)).map(api -> api.id())
                .forEach(providers::add);
        if (providers.size() != 1) return;
        sites.add(new Site(caller, providers.iterator().next(), target.owner().replace('/', '.'), target.name(),
                origin.owner().replace('/', '.') + "#" + origin.name() + origin.descriptor()));
    }

    private static List<Finding> findings(List<Row> rows, String module, int threshold, List<Site> sites,
                                          Set<String> colocatedPeers) {
        List<Finding> result = new ArrayList<>();
        Map<Chat, Map<Long, Long>> totals = new LinkedHashMap<>();
        Map<Chat, List<Row>> contributors = new LinkedHashMap<>();
        for (Row row : rows) {
            Key key = row.key();
            boolean boundary = key.caller().equals(module) || key.callee().equals(module);
            if (boundary && !colocatedPeers.contains(key.caller()) && !colocatedPeers.contains(key.callee())) {
                Chat chat = new Chat(key.test(), key.callee(), key.contract(), key.method());
                Map<Long, Long> roots = totals.computeIfAbsent(chat, ignored -> new HashMap<>());
                row.roots().forEach((root, count) -> roots.merge(root, count, Long::sum));
                contributors.computeIfAbsent(chat, ignored -> new ArrayList<>()).add(row);
                var evidence = evidence("test", key.test(), "caller", key.caller(), "callee", key.callee(),
                        "contract", key.contract(), "method", key.method(), "count", Long.toString(row.count()),
                        "in-transaction", Long.toString(row.transaction()));
                result.add(finding(Kind.MEASURED_CALL_VOLUME, Severity.INFO, evidence, List.of(row), sites,
                        "Observed starts for this test; the volume belongs to the group of possible sites.",
                        "Review the most frequently used groups for batching or other remote-call costs."));
            }
            for (Nested nested : row.nested()) {
                List<String> chain = nested.chain();
                if (!chain.contains(module)) continue;
                boolean crosses = false;
                for (int i = 1; i < chain.size(); i++) {
                    String from = chain.get(i - 1);
                    String to = chain.get(i);
                    boolean fromTarget = from.equals(module) || colocatedPeers.contains(from);
                    boolean toTarget = to.equals(module) || colocatedPeers.contains(to);
                    if (fromTarget != toTarget) {
                        crosses = true;
                        break;
                    }
                }
                if (!crosses) continue;
                var evidence = evidence("test", key.test(), "caller", key.caller(), "callee", key.callee(),
                        "contract", key.contract(), "method", key.method(),
                        "chain", String.join(" -> ", chain),
                        "count", Long.toString(nested.count()));
                result.add(finding(Kind.BOUNCE_BACK, Severity.COST, evidence, List.of(row), sites,
                        "This recorded chain adds remote round trips; sites are possible group origins.",
                        "Batch work or remove the callback."));
            }
        }
        totals.forEach((chat, roots) -> {
            long max = roots.values().stream().mapToLong(Long::longValue).max().orElse(0);
            if (max > threshold) {
                var evidence = evidence("test", chat.test(), "callee", chat.callee(), "contract", chat.contract(),
                        "method", chat.method(), "count", Long.toString(max), "threshold", Integer.toString(threshold));
                result.add(finding(Kind.CHATTY_CALL, Severity.COST, evidence, contributors.get(chat), sites,
                        "A root made repeated calls; volume belongs to the group of possible sites.",
                        "Batch calls or reduce remote round trips."));
            }
        });
        return List.copyOf(result);
    }

    private static LinkedHashMap<String, String> evidence(String... pairs) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put(pairs[i], pairs[i + 1]);
        return result;
    }

    private static Finding finding(Kind kind, Severity severity, LinkedHashMap<String, String> evidence,
                                   List<Row> rows, List<Site> sites, String message, String fix) {
        Set<String> members = new TreeSet<>();
        for (Row row : rows) {
            Key key = row.key();
            sites.stream().filter(site -> site.caller().equals(key.caller()) && site.callee().equals(key.callee())
                    && site.contract().equals(key.contract())
                    && site.method().equals(key.method())).map(Site::origin).forEach(members::add);
        }
        evidence.put("call-site", members.isEmpty() ? "not visible to bytecode" : String.join("; ", members));
        List<String> classes = members.stream().map(member -> member.substring(0, member.indexOf('#')))
                .distinct().sorted().toList();
        return new Finding(kind, severity, evidence, classes, List.copyOf(members), message, fix);
    }
}
