package io.nop.devtools.recorder.replay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mode 2 H2 确定性回放结果（plan 2598 Phase 4）。
 */
public class ReplayResult {
    private final List<Map<String, Object>> stepResults = new ArrayList<>();
    private final List<Map<String, Object>> captureGaps = new ArrayList<>();
    private final Map<String, Object> extractedVars = new LinkedHashMap<>();

    public List<Map<String, Object>> stepResults() {
        return stepResults;
    }

    public List<Map<String, Object>> captureGaps() {
        return captureGaps;
    }

    public Map<String, Object> extractedVars() {
        return extractedVars;
    }
}
