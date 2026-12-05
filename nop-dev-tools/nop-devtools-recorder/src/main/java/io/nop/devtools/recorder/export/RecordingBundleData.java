package io.nop.devtools.recorder.export;

import io.nop.devtools.recorder.lineage.RecordedStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导出输入：封存会话的语义数据（plan 2598 Phase 4）。由会话条目装配而来
 * （见 RecordingBundleDataAssembler）。
 */
public class RecordingBundleData {
    private final String recordingSessionId;
    private final String bundleLabel;

    private List<RecordedStep> steps = new ArrayList<>();
    /** readSet Before-Image：entityName → 行列表 */
    private Map<String, List<Map<String, Object>>> readSetRows = new LinkedHashMap<>();
    private List<Map<String, Object>> captureGaps = new ArrayList<>();
    private List<Map<String, Object>> sqlTrace = new ArrayList<>();
    private Map<String, Object> envFingerprint = new LinkedHashMap<>();
    private Map<String, Object> authProfile = new LinkedHashMap<>();
    private Map<String, Object> clockAnchor = new LinkedHashMap<>();
    private Map<String, Object> metadata = new LinkedHashMap<>();
    /** 前端 DevSession 文件引用；非空时合并进 <bundle>/frontend/session.json */
    private String frontendSessionRef;
    /** FT4.3（plan 2606）：实时上行合并的前端条目（source=frontend），导出为 frontend/client-entries.json5。 */
    private List<Map<String, Object>> clientEntries = new ArrayList<>();

    public RecordingBundleData(String recordingSessionId, String bundleLabel) {
        this.recordingSessionId = recordingSessionId;
        this.bundleLabel = bundleLabel;
    }

    public String recordingSessionId() {
        return recordingSessionId;
    }

    public String bundleLabel() {
        return bundleLabel;
    }

    public List<RecordedStep> steps() {
        return steps;
    }

    public RecordingBundleData setSteps(List<RecordedStep> steps) {
        this.steps = steps == null ? new ArrayList<>() : steps;
        return this;
    }

    public Map<String, List<Map<String, Object>>> readSetRows() {
        return readSetRows;
    }

    public RecordingBundleData setReadSetRows(Map<String, List<Map<String, Object>>> readSetRows) {
        this.readSetRows = readSetRows == null ? new LinkedHashMap<>() : readSetRows;
        return this;
    }

    public List<Map<String, Object>> captureGaps() {
        return captureGaps;
    }

    public RecordingBundleData setCaptureGaps(List<Map<String, Object>> captureGaps) {
        this.captureGaps = captureGaps == null ? new ArrayList<>() : captureGaps;
        return this;
    }

    public List<Map<String, Object>> sqlTrace() {
        return sqlTrace;
    }

    public RecordingBundleData setSqlTrace(List<Map<String, Object>> sqlTrace) {
        this.sqlTrace = sqlTrace == null ? new ArrayList<>() : sqlTrace;
        return this;
    }

    public Map<String, Object> envFingerprint() {
        return envFingerprint;
    }

    public RecordingBundleData setEnvFingerprint(Map<String, Object> envFingerprint) {
        this.envFingerprint = envFingerprint == null ? new LinkedHashMap<>() : envFingerprint;
        return this;
    }

    public Map<String, Object> authProfile() {
        return authProfile;
    }

    public RecordingBundleData setAuthProfile(Map<String, Object> authProfile) {
        this.authProfile = authProfile == null ? new LinkedHashMap<>() : authProfile;
        return this;
    }

    public Map<String, Object> clockAnchor() {
        return clockAnchor;
    }

    public RecordingBundleData setClockAnchor(Map<String, Object> clockAnchor) {
        this.clockAnchor = clockAnchor == null ? new LinkedHashMap<>() : clockAnchor;
        return this;
    }

    public Map<String, Object> metadata() {
        return metadata;
    }

    public RecordingBundleData setMetadata(Map<String, Object> metadata) {
        this.metadata = metadata == null ? new LinkedHashMap<>() : metadata;
        return this;
    }

    public List<Map<String, Object>> clientEntries() {
        return clientEntries;
    }

    public void setClientEntries(List<Map<String, Object>> clientEntries) {
        this.clientEntries = clientEntries;
    }

    public String frontendSessionRef() {
        return frontendSessionRef;
    }

    public RecordingBundleData setFrontendSessionRef(String frontendSessionRef) {
        this.frontendSessionRef = frontendSessionRef;
        return this;
    }
}
