package io.github.rey5137.topolith.tooling;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;
import io.github.rey5137.topolith.tooling.internal.BlockerFindings;
import io.github.rey5137.topolith.tooling.internal.CallSiteIndex;

/** The build-time extraction analysis entry point (R-REP-01). */
@Incubating
public final class ExtractionReport {
    private final String moduleId;
    private final InputsSummary inputs;
    private final List<Finding> findings;

    ExtractionReport(String moduleId, InputsSummary inputs, List<Finding> findings) {
        this.moduleId = Objects.requireNonNull(moduleId, "moduleId");
        this.inputs = Objects.requireNonNull(inputs, "inputs");
        this.findings = findings.stream().sorted(Comparator.comparing(Finding::severity)
                .thenComparing(Finding::kind).thenComparing(Finding::classes, ExtractionReport::compareNames)
                .thenComparing(Finding::members, ExtractionReport::compareNames)
                .thenComparing(Finding::message).thenComparing(Finding::fix)).toList();
    }

    public String moduleId() { return moduleId; }
    public InputsSummary inputs() { return inputs; }
    public List<Finding> findings() { return findings; }

    @Override
    public boolean equals(Object other) {
        return other instanceof ExtractionReport that && moduleId.equals(that.moduleId)
                && inputs.equals(that.inputs) && findings.equals(that.findings);
    }

    @Override
    public int hashCode() { return Objects.hash(moduleId, inputs, findings); }

    public enum Severity { BLOCKER, COST, INFO }

    public enum Kind { FROZEN_NON_API_REFERENCE, PROHIBITED_TYPE, UNROUTABLE_CONTRACT, SHARED_TABLE }

    public record Finding(Kind kind, Severity severity, List<String> classes, List<String> members,
                          String message, String fix) {
        public Finding {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(severity, "severity");
            classes = classes.stream().sorted().toList();
            members = members.stream().sorted().toList();
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(fix, "fix");
        }
    }

    private static int compareNames(List<String> left, List<String> right) {
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int result = left.get(i).compareTo(right.get(i));
            if (result != 0) return result;
        }
        return Integer.compare(left.size(), right.size());
    }

    /** No analysis switches are needed by the input-only report. */
    public record Options() {
        public static Options defaults() {
            return new Options();
        }
    }

    public record InputsSummary(int modules, int apis, int baselines, int migrations, int classes,
                                int skippedClasses) { }

    public int reportVersion() {
        return 1;
    }

    public static ExtractionReport analyze(List<Path> classPath, String moduleId, Options options) throws IOException {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(options, "options");
        ClassPathModel model = ClassPathModel.read(classPath);
        var matches = model.modules().stream().filter(module -> module.id().equals(moduleId)).toList();
        CallSiteIndex index = new CallSiteIndex(model);
        if (matches.isEmpty() || index.classes().stream().noneMatch(type ->
                type.name().startsWith(matches.getFirst().packageName().replace('.', '/') + "/")
                        && !type.name().endsWith("/package-info") && !type.name().endsWith("/module-info"))) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0081,
                    "Module '" + moduleId + "' is unknown or its implementation is absent from the host class path.",
                    "Add the module implementation to the host runtime class path."));
        }
        return new ExtractionReport(moduleId, new InputsSummary(model.modules().size(), model.apis().size(),
                model.baselines().size(), model.migrations().size(), model.classes().size(), index.skippedClasses()),
                BlockerFindings.analyze(model, matches.getFirst(), index));
    }
}
