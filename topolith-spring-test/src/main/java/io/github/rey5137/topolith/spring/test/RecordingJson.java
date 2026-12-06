package io.github.rey5137.topolith.spring.test;

import java.util.LinkedHashMap;
import java.util.Map;

/** The ordered, payload-free v2 audit representation (D-231, D-233). */
final class RecordingJson {
    private RecordingJson() { }

    static Map<String, Boolean> capabilities() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (String name : io.github.rey5137.topolith.core.internal.RecordingFiles.CAPABILITIES) {
            result.put(name, false);
        }
        return result;
    }

    static Map<String, Object> audit(RecordingAudit.Snapshot audit) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("eligible-starts", audit.eligibleStarts());
        result.put("attributed", audit.attributed());
        result.put("unattributed", audit.unattributed());
        result.put("late", audit.late());
        result.put("fixture", audit.fixture());
        result.put("autonomous", audit.autonomous());
        result.put("linkage-gaps", audit.linkageGaps());
        result.put("outstanding", audit.outstanding());
        result.put("unlinked-attributed", audit.unlinkedAttributed());
        result.put("reasons", audit.reasons().stream().map(entry -> {
            Map<String, Object> reason = new LinkedHashMap<>();
            reason.put("category", entry.reason().category());
            reason.put("code", entry.reason().code());
            reason.put("count", entry.count());
            RecordingAudit.Tuple tuple = entry.reason().tuple();
            if (tuple != null) {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("caller", tuple.caller());
                value.put("callee", tuple.callee());
                value.put("contract", tuple.contract());
                value.put("method", tuple.method());
                reason.put("tuple", value);
            }
            if (entry.reason().test() != null) { reason.put("test", entry.reason().test()); }
            return reason;
        }).toList());
        return result;
    }

    static String encode(Object value) {
        return io.github.rey5137.topolith.core.internal.RecordingFiles.encode(value);
    }
}
