package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Structured outcome of one repair call (plan D1): it is not a bare boolean. It names the
 * action, the target version, the source and terminal history state, the attempt that was
 * used or allocated, the affected change ids, whether the action was destructive or fake, and
 * the other residues that were only reported.
 *
 * <p>An unsuccessful repair is reported as a typed exception (never as a result with
 * {@code success=false} only), so this carrier always describes a completed action.</p>
 */
public final class MigrationRepairResult {

    private RepairOption.Kind action;
    private String version;
    private String sourceState;
    private String terminalState;
    private Integer attempt;
    private Integer compensationAttempt;
    private final List<String> changeIds = new ArrayList<>();
    private final List<String> reportedResidues = new ArrayList<>();
    private boolean destructive;
    private boolean fake;
    private long executionTime;
    private String detail;

    public RepairOption.Kind getAction() {
        return action;
    }

    public void setAction(RepairOption.Kind action) {
        this.action = action;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getSourceState() {
        return sourceState;
    }

    public void setSourceState(String sourceState) {
        this.sourceState = sourceState;
    }

    public String getTerminalState() {
        return terminalState;
    }

    public void setTerminalState(String terminalState) {
        this.terminalState = terminalState;
    }

    public Integer getAttempt() {
        return attempt;
    }

    public void setAttempt(Integer attempt) {
        this.attempt = attempt;
    }

    public Integer getCompensationAttempt() {
        return compensationAttempt;
    }

    public void setCompensationAttempt(Integer compensationAttempt) {
        this.compensationAttempt = compensationAttempt;
    }

    /** The change ids touched by the action (the attempt's rows, or the new attempt's rows). */
    public List<String> getChangeIds() {
        return Collections.unmodifiableList(changeIds);
    }

    public void addChangeId(String changeId) {
        changeIds.add(changeId);
    }

    /** The other residual versions the command saw but did not modify (D1). */
    public List<String> getReportedResidues() {
        return Collections.unmodifiableList(reportedResidues);
    }

    public void addReportedResidue(String version) {
        reportedResidues.add(version);
    }

    public boolean isDestructive() {
        return destructive;
    }

    public void setDestructive(boolean destructive) {
        this.destructive = destructive;
    }

    public boolean isFake() {
        return fake;
    }

    public void setFake(boolean fake) {
        this.fake = fake;
    }

    public long getExecutionTime() {
        return executionTime;
    }

    public void setExecutionTime(long executionTime) {
        this.executionTime = executionTime;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    @Override
    public String toString() {
        return "MigrationRepairResult{action=" + action + ", version=" + version
                + ", sourceState=" + sourceState + ", terminalState=" + terminalState
                + ", attempt=" + attempt + ", compensationAttempt=" + compensationAttempt
                + ", changeIds=" + changeIds + ", reportedResidues=" + reportedResidues
                + ", destructive=" + destructive + ", fake=" + fake + '}';
    }
}
