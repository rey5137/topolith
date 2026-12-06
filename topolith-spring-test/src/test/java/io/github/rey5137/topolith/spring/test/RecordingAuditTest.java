package io.github.rey5137.topolith.spring.test;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordingAuditTest {
    @Test
    void ac_test_45_partition_is_disjoint_while_gap_reasons_can_overlap() {
        var audit = new RecordingAudit();
        var tuple = new RecordingAudit.Tuple("alpha", "beta", "example.Contract", "read");
        audit.start("attributed", null, tuple, "example.Test#test", false);
        audit.start("attributed", null, tuple, "example.Test#test", true);
        audit.start("late", "finished-invocation", tuple, "example.Test#test", false);
        audit.start("fixture", "startup", tuple, null, false);
        audit.start("unattributed", "autonomous-broker", tuple, null, false);
        audit.start("unattributed", "missing-token", tuple, null, false);
        audit.start("unattributed", "missing-token", tuple, null, true);
        var snapshot = audit.snapshot();
        assertEquals(7, snapshot.eligibleStarts());
        assertEquals(snapshot.eligibleStarts(),
                snapshot.attributed() + snapshot.unattributed() + snapshot.late() + snapshot.fixture());
        assertEquals(1, snapshot.autonomous());
        assertEquals(2, snapshot.linkageGaps());
        assertEquals(1, snapshot.unlinkedAttributed());
        assertEquals(2, snapshot.reasons().stream().filter(entry -> entry.reason().code().equals("missing-token"))
                .findFirst().orElseThrow().count());
        assertTrue(snapshot.failed());
    }

    @Test
    void ac_test_45_infrastructure_failures_are_diagnostics_without_fabricated_starts() {
        var audit = new RecordingAudit();
        assertFalse(audit.snapshot().failed());
        audit.failure("infrastructure", "missing-infrastructure", null, null);
        audit.failure("outstanding", "deadline", null, "example.Test#test");
        assertTrue(audit.snapshot().failed());
        assertEquals(0, audit.snapshot().eligibleStarts());
        assertEquals("infrastructure", audit.snapshot().reasons().getFirst().reason().category());
        assertEquals("outstanding", audit.snapshot().reasons().getLast().reason().category());
    }
}
