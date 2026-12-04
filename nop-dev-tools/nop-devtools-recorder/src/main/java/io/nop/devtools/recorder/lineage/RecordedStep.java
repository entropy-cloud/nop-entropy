package io.nop.devtools.recorder.lineage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个按因果拓扑排好序的已录制 API 步骤（plan 2598 Phase 4 血缘算法输入）。
 */
public class RecordedStep {
    private final int index;
    private final String requestId;
    private final String protocol;
    private final String operationName;
    private final long clientSeq;
    private final long serverSeq;
    private Map<String, Object> request = new LinkedHashMap<>();
    private Map<String, Object> response = new LinkedHashMap<>();
    /** 每项：entity / rowKey / op(insert|update|delete) / afterData / beforeData */
    private List<Map<String, Object>> committedWrites = new ArrayList<>();
    /** 本步骤读取过的实体名（写-读锁边依据） */
    private List<String> readEntities = new ArrayList<>();
    /** 经 RecordingVarCollector 采集的显式动态变量：name / propName / value */
    private List<Map<String, Object>> explicitVars = new ArrayList<>();

    /** FT3.1（plan 2605）：步骤所属事务标识（写时绑定；orm-change-discarded 匹配回滚面）。 */
    private String txnId;

    public RecordedStep(int index, String requestId, String protocol, String operationName,
                        long clientSeq, long serverSeq) {
        this.index = index;
        this.requestId = requestId;
        this.protocol = protocol;
        this.operationName = operationName;
        this.clientSeq = clientSeq;
        this.serverSeq = serverSeq;
    }

    public String txnId() {
        return txnId;
    }

    public RecordedStep setTxnId(String txnId) {
        this.txnId = txnId;
        return this;
    }

    public int index() {
        return index;
    }

    public String requestId() {
        return requestId;
    }

    public String protocol() {
        return protocol;
    }

    public String operationName() {
        return operationName;
    }

    public long clientSeq() {
        return clientSeq;
    }

    public long serverSeq() {
        return serverSeq;
    }

    public Map<String, Object> request() {
        return request;
    }

    public RecordedStep setRequest(Map<String, Object> request) {
        this.request = request == null ? new LinkedHashMap<>() : request;
        return this;
    }

    public Map<String, Object> response() {
        return response;
    }

    public RecordedStep setResponse(Map<String, Object> response) {
        this.response = response == null ? new LinkedHashMap<>() : response;
        return this;
    }

    public List<Map<String, Object>> committedWrites() {
        return committedWrites;
    }

    public RecordedStep setCommittedWrites(List<Map<String, Object>> committedWrites) {
        this.committedWrites = committedWrites == null ? new ArrayList<>() : committedWrites;
        return this;
    }

    public List<String> readEntities() {
        return readEntities;
    }

    public RecordedStep setReadEntities(List<String> readEntities) {
        this.readEntities = readEntities == null ? new ArrayList<>() : readEntities;
        return this;
    }

    public List<Map<String, Object>> explicitVars() {
        return explicitVars;
    }

    public RecordedStep setExplicitVars(List<Map<String, Object>> explicitVars) {
        this.explicitVars = explicitVars == null ? new ArrayList<>() : explicitVars;
        return this;
    }
}
