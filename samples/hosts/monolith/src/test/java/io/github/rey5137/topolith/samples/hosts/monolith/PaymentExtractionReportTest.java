package io.github.rey5137.topolith.samples.hosts.monolith;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.rey5137.topolith.tooling.ExtractionReport;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentExtractionReportTest {
    @Test
    void ac_rep_18_payment_report_has_zero_blockers() throws Exception {
        // Maven resolves runtime scope separately, so test-only jars and test-classes never reach the analyzer.
        Set<Path> runtime = new HashSet<>(paths(Files.readString(Path.of("target/report-runtime-classpath.txt"))));
        runtime.add(Path.of("target/classes").toAbsolutePath().normalize());
        List<Path> classpath = paths(System.getProperty("java.class.path")).stream().filter(runtime::contains).toList();
        assertTrue(classpath.containsAll(runtime), "The test class path must include every host runtime entry");
        var report = ExtractionReport.analyze(classpath, "payment", ExtractionReport.Options.defaults());
        long blockers = count(report, Severity.BLOCKER);
        long costs = count(report, Severity.COST);
        long info = count(report, Severity.INFO);
        System.out.printf("payment report: blockers=%d cost=%d info=%d%n", blockers, costs, info);
        assertEquals(0, blockers, () -> "cost=" + costs + " info=" + info + " findings=" + report.findings());
    }

    private static List<Path> paths(String value) {
        return Arrays.stream(value.trim().split(Pattern.quote(File.pathSeparator)))
                .map(path -> Path.of(path).toAbsolutePath().normalize()).toList();
    }

    private static long count(ExtractionReport report, Severity severity) {
        return report.findings().stream().filter(finding -> finding.severity() == severity).count();
    }
}
