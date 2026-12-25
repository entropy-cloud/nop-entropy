package io.nop.artifactpatch.core.applier;

import java.util.List;
import java.util.Map;

/** Result of an apply run (design §9.4/§11.2 JSON shapes). */
public record ApplyReport(boolean dryRun, String overallState,
        List<Map<String, Object>> artifacts, List<String> wouldWrite, List<String> written,
        List<Map<String, Object>> warnings) {
}
