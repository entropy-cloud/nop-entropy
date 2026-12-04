package io.nop.devtools.recorder.lineage;

import java.util.ArrayList;
import java.util.List;

/**
 * 血缘变量产出源（plan 2598 §6.2 Step 1 Producer Registry 条目）。
 */
public class LineageProducer {
    private final String varName;
    private final Object value;
    private final int stepIndex;
    private final String stdDataType;
    private final String sourceKind;
    private final String originEntity;
    private final String originCol;
    private final String propName;
    private final int insertOrdinalInStep;
    private final String explicitVarName;
    private final List<String> responseJsonPaths = new ArrayList<>();

    public LineageProducer(String varName, Object value, int stepIndex, String stdDataType,
                           String sourceKind, String originEntity, String originCol, String propName,
                           int insertOrdinalInStep, String explicitVarName) {
        this.varName = varName;
        this.value = value;
        this.stepIndex = stepIndex;
        this.stdDataType = stdDataType;
        this.sourceKind = sourceKind;
        this.originEntity = originEntity;
        this.originCol = originCol;
        this.propName = propName;
        this.insertOrdinalInStep = insertOrdinalInStep;
        this.explicitVarName = explicitVarName;
    }

    public String varName() {
        return varName;
    }

    public Object value() {
        return value;
    }

    public int stepIndex() {
        return stepIndex;
    }

    public String stdDataType() {
        return stdDataType;
    }

    public String sourceKind() {
        return sourceKind;
    }

    public String originEntity() {
        return originEntity;
    }

    public String originCol() {
        return originCol;
    }

    public String propName() {
        return propName;
    }

    public int insertOrdinalInStep() {
        return insertOrdinalInStep;
    }

    public String explicitVarName() {
        return explicitVarName;
    }

    public List<String> responseJsonPaths() {
        return responseJsonPaths;
    }
}
