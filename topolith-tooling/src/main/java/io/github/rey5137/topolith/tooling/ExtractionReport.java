package io.github.rey5137.topolith.tooling;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import io.github.rey5137.topolith.tooling.internal.BlockerFindings;
import io.github.rey5137.topolith.tooling.internal.CallSiteIndex;
import io.github.rey5137.topolith.tooling.internal.CostFindings;
import io.github.rey5137.topolith.tooling.internal.RecordedEvidence;
import io.github.rey5137.topolith.tooling.internal.topology.TopologyFile;

/** The build-time extraction analysis entry point (R-REP-01). */
@Incubating
public final class ExtractionReport {
    private static final List<String> NOT_VISIBLE = List.of(
            "Reflection",
            "SpEL",
            "Spring Data derived and native queries",
            "String-built SQL",
            "Physical naming strategies",
            "Calls through a dependency absent from the host class path",
            "Higher-order calls outside Iterable.forEach, Map.forEach, Iterator.forEachRemaining and java.util.stream",
            "Recorded calls measure eligible internal observations only; skipped modes, disabled observations and "
                    + "unexecuted code are unmeasured. Absence of a finding does not prove absence of call cost.");
    private final String moduleId;
    private final InputsSummary inputs;
    private final List<Finding> findings;
    private Recording recording = new Recording(null, null, "not-requested", "unknown", "unknown",
            "unknown", List.of(), null);

    ExtractionReport(String moduleId, InputsSummary inputs, List<Finding> findings) {
        this.moduleId = Objects.requireNonNull(moduleId, "moduleId");
        this.inputs = Objects.requireNonNull(inputs, "inputs");
        this.findings = findings.stream().sorted(Comparator.comparing(Finding::severity)
                .thenComparing(Finding::kind).thenComparing(ExtractionReport::compareVolume)
                .thenComparing(Finding::classes, ExtractionReport::compareNames)
                .thenComparing(Finding::members, ExtractionReport::compareNames)
                .thenComparing(finding -> finding.evidence().entrySet().stream()
                        .map(entry -> entry.getKey() + "=" + entry.getValue()).toList(), ExtractionReport::compareNames)
                .thenComparing(Finding::message).thenComparing(Finding::fix)).toList();
    }

    ExtractionReport(String moduleId, InputsSummary inputs, List<Finding> findings, Recording recording) {
        this(moduleId, inputs, findings);
        this.recording = Objects.requireNonNull(recording);
    }

    public String moduleId() { return moduleId; }
    public InputsSummary inputs() { return inputs; }
    public List<Finding> findings() { return findings; }
    public Recording recording() { return recording; }

    /** Returns a report with the supplied recording diagnostics. */
    public ExtractionReport withRecording(Recording value) {
        return new ExtractionReport(moduleId, inputs, findings, value);
    }

    /** Returns a report including additional unreadable input names. */
    public ExtractionReport withUnreadable(List<String> names) {
        var all = new ArrayList<>(inputs.unreadable());
        names.stream().filter(name -> !all.contains(name)).forEach(all::add);
        var updated = new InputsSummary(inputs.modules(), inputs.apis(), inputs.baselines(), inputs.migrations(),
                inputs.classes(), inputs.skippedClasses(), all, inputs.recordedFiles(), inputs.recordedTests());
        return new ExtractionReport(moduleId, updated, findings, recording);
    }

    public record Recording(Integer formatVersion, String runId, String coverage, String coverageScope,
                            String status, String policy, List<Map<String, Object>> contexts,
                            Map<String, Object> audit) { }

    /** Fixed limits of static analysis, also present in both report renderings (R-REP-02). */
    public List<String> notVisible() {
        var limits = new ArrayList<>(NOT_VISIBLE);
        if ("launcher-session".equals(recording.coverageScope())) {
            limits.add("Launcher-session coverage has no independent execution inventory.");
        }
        if ("exclusive-context".equals(recording.policy()) || "mixed".equals(recording.policy())) {
            limits.add("Exclusive-context ownership is not causal attribution.");
        }
        return List.copyOf(limits);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ExtractionReport that && moduleId.equals(that.moduleId)
                && inputs.equals(that.inputs) && findings.equals(that.findings) && recording.equals(that.recording)
                && notVisible().equals(that.notVisible());
    }

    @Override
    public int hashCode() { return Objects.hash(moduleId, inputs, findings, recording, notVisible()); }

    public enum Severity { BLOCKER, COST, INFO }

    public enum Kind {
        FROZEN_NON_API_REFERENCE, PROHIBITED_TYPE, UNROUTABLE_CONTRACT, SHARED_TABLE,
        REMOTE_CALL_SITE, TRANSACTIONAL_BOUNDARY, CALL_IN_LOOP, EVENT_BOUNDARY, REQUIRED_PEER, AUDIENCE_ROUTE,
        CHATTY_CALL, BOUNCE_BACK, MEASURED_CALL_VOLUME
    }

    /**
     * One finding. {@code evidence} names each role in the finding (keys per kind in R-REP-01, D-223), in insertion
     * order; {@code classes} and {@code members} list every name involved, in analysis order.
     */
    public record Finding(Kind kind, Severity severity, Map<String, String> evidence, List<String> classes,
                          List<String> members, String message, String fix) {
        public Finding {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(severity, "severity");
            evidence = Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
            evidence.forEach((key, value) -> {
                Objects.requireNonNull(key, "evidence key");
                Objects.requireNonNull(value, "evidence value");
            });
            classes = List.copyOf(classes);
            members = List.copyOf(members);
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(fix, "fix");
        }
    }

    private static int compareVolume(Finding left, Finding right) {
        if (left.kind() != Kind.MEASURED_CALL_VOLUME || right.kind() != Kind.MEASURED_CALL_VOLUME) return 0;
        int test = left.evidence().get("test").compareTo(right.evidence().get("test"));
        if (test != 0) return test;
        int count = Long.compare(Long.parseLong(right.evidence().get("count")),
                Long.parseLong(left.evidence().get("count")));
        if (count != 0) return count;
        for (String key : List.of("caller", "callee", "contract", "method")) {
            int compared = left.evidence().get(key).compareTo(right.evidence().get(key));
            if (compared != 0) return compared;
        }
        return 0;
    }

    private static int compareNames(List<String> left, List<String> right) {
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int result = left.get(i).compareTo(right.get(i));
            if (result != 0) return result;
        }
        return Integer.compare(left.size(), right.size());
    }

    /** Analysis switches set through {@code defaults().withX(...)} (D-223). */
    public record Options(Path recordedCalls, int chattyThreshold, Path recordingRoot, String runId) {
        public Options(Path recordedCalls, int chattyThreshold) { this(recordedCalls, chattyThreshold, null, null); }
        public Options() { this(null, 10); }
        public Options {
            if ((recordingRoot == null) != (runId == null) || (recordedCalls != null && runId != null)) {
                throw new IllegalArgumentException("Select either legacy files or a recording root and run id");
            }
            if (chattyThreshold < 0) throw new IllegalArgumentException("chattyThreshold must be non-negative");
        }
        public static Options defaults() { return new Options(); }
        public Options withRecordedCalls(Path path) { return new Options(path, chattyThreshold, null, null); }
        public Options withRecordingRun(Path root, String id) {
            return new Options(null, chattyThreshold, Objects.requireNonNull(root), Objects.requireNonNull(id));
        }
        public Options withChattyThreshold(int value) {
            return new Options(recordedCalls, value, recordingRoot, runId);
        }
    }

    /** The topology and deployable used to place the selected module (D-250). */
    @Incubating
    public record Target(Path topologyFile, String deployable) {
        public Target {
            Objects.requireNonNull(topologyFile, "topologyFile");
            Objects.requireNonNull(deployable, "deployable");
        }
    }

    public static Target withTarget(Path file, String deployable) {
        return new Target(file, deployable);
    }

    /**
     * {@code unreadable} names each input the report could not read and so could not analyse: a dotted class name
     * ASM cannot read or a migration path that does not parse (D-225).
     */
    public record InputsSummary(int modules, int apis, int baselines, int migrations, int classes,
                                int skippedClasses, List<String> unreadable, int recordedFiles, int recordedTests) {
        public InputsSummary(int modules, int apis, int baselines, int migrations, int classes,
                             int skippedClasses, List<String> unreadable) {
            this(modules, apis, baselines, migrations, classes, skippedClasses, unreadable, 0, 0);
        }
        public InputsSummary {
            unreadable = List.copyOf(unreadable);
        }
    }

    /** At most ten names, then a count of the rest; the report keeps the full list. */
    private static String names(List<String> names) {
        String shown = String.join(", ", names.subList(0, Math.min(10, names.size())));
        return names.size() > 10 ? shown + " and " + (names.size() - 10) + " more" : shown;
    }

    public int reportVersion() {
        return 1;
    }

    private static Set<String> colocatedPeers(String moduleId, Target target) {
        if (target == null) return Collections.emptySet();
        TopologyFile topology = TopologyFile.read(target.topologyFile());
        var modules = topology.deployable(target.deployable()).modules();
        var moved = modules.get(moduleId);
        if (moved == null || moved.mode() != Mode.INTERNAL) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0088,
                    "Topology file '" + target.topologyFile() + "': report target '" + target.deployable()
                            + "' does not run module '" + moduleId + "' internally.",
                    "Select a deployable that runs '" + moduleId
                            + "' internally, or set its mode to internal in the target deployable."));
        }
        Set<String> peers = new HashSet<>();
        modules.forEach((id, entry) -> {
            if (!moduleId.equals(id) && entry.mode() == Mode.INTERNAL) peers.add(id);
        });
        return peers;
    }

    public static ExtractionReport analyze(List<Path> classPath, String moduleId, Options options) throws IOException {
        return analyze(classPath, moduleId, options, null);
    }

    /** Analyzes the selected placement. A null target uses the host placement. */
    public static ExtractionReport analyze(List<Path> classPath, String moduleId, Options options, Target target)
            throws IOException {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(options, "options");
        ClassPathModel model = ClassPathModel.read(classPath);
        var matches = model.modules().stream().filter(module -> module.id().equals(moduleId)).toList();
        CallSiteIndex index = new CallSiteIndex(model);
        if (matches.isEmpty() || index.classes().stream().noneMatch(type ->
                type.name().startsWith(matches.getFirst().packageName().replace('.', '/') + "/")
                        && !type.name().endsWith("/package-info") && !type.name().endsWith("/module-info"))) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0081,
                    "Module '" + moduleId + "' is unknown or its implementation is absent from the host class path"
                            + (index.skippedClasses() == 0 ? "."
                            : "; " + index.skippedClasses() + " class(es) were skipped as unreadable ("
                                    + names(index.unreadableClasses()) + ") and may be the module."),
                    "Add the module implementation to the host runtime class path."
                            + (index.skippedClasses() == 0 ? ""
                            : " Compile with a Java release ASM can read, or upgrade Topolith.")));
        }
        Set<String> peers = colocatedPeers(moduleId, target);
        var findings = new ArrayList<>(BlockerFindings.analyze(model, matches.getFirst(), index, peers));
        findings.addAll(CostFindings.analyze(model, matches.getFirst(), index, peers));
        var recorded = options.runId() == null
                ? RecordedEvidence.read(options.recordedCalls(), moduleId, options.chattyThreshold(),
                        model, index, peers)
                : RecordedEvidence.readRun(options.recordingRoot(), options.runId(), moduleId,
                        options.chattyThreshold(), model, index, peers);
        findings.addAll(recorded.findings());
        var inputs = summarize(model, index, recorded.unreadable(), recorded.files(), recorded.tests());
        return new ExtractionReport(moduleId, inputs, findings, recorded.recording());
    }

    /** Reports independent input counts and diagnostics after target selection failed. */
    public static ExtractionReport forFailedTarget(List<Path> classPath, String moduleId, Recording recording)
            throws IOException {
        ClassPathModel model = ClassPathModel.read(classPath);
        var inputs = summarize(model, new CallSiteIndex(model), List.of(), 0, 0);
        return new ExtractionReport(moduleId, inputs, List.of(), recording);
    }

    private static InputsSummary summarize(ClassPathModel model, CallSiteIndex index,
                                           List<String> recordedUnreadable, int recordedFiles, int recordedTests) {
        var unreadable = new TreeSet<>(index.unreadableClasses());
        unreadable.addAll(model.unreadableMigrations());
        unreadable.addAll(recordedUnreadable);
        return new InputsSummary(model.modules().size(), model.apis().size(),
                model.baselines().size(), model.migrations().size(), model.classes().size(), index.skippedClasses(),
                List.copyOf(unreadable), recordedFiles, recordedTests);
    }
}
