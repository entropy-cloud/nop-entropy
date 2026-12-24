/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One planned version key of {@code plan} (plan D1): the derived {@code info} state plus its
 * raw ledger evidence, exactly one {@code {action, reason, executable}} triple and the
 * declared metadata of every change.
 *
 * <p>The action is a view of the twelve-state derivation, never a replacement: {@link #getState()}
 * and {@link #getLedgerState()} stay on the entry. The entry carries no before-image content and
 * no data value.</p>
 */
public final class MigrationPlanEntry {

    private final String version;
    private final MigrationInfoEntry.Type type;
    private final MigrationInfoState state;
    private final String ledgerState;
    private final boolean applied;
    private final List<String> flags;
    private final MigrationPlanAction action;
    private final MigrationPlanReason reason;
    private final boolean selected;
    private final boolean executable;
    private final boolean blocked;
    private final String description;
    private final LocalDateTime installedOn;
    private final Long executionTime;
    private final String checksum;
    private final String checksumVersion;
    private final String errorCode;
    private final String errorMessage;
    private final List<MigrationProblemCode> problemCodes;
    private final List<RepairOption.Kind> repairActions;
    private final List<MigrationChangePlan> changes;
    // dry-run-only outcome (plan D4/D12): null/false on a plain plan entry
    private final boolean wouldSkip;
    private final boolean wouldMarkRan;
    private final MigrationEquivalenceDomain equivalenceDomain;
    private final MigrationEquivalenceReason equivalenceReason;

    public MigrationPlanEntry(String version, MigrationInfoEntry.Type type, MigrationInfoState state,
                              String ledgerState, boolean applied, List<String> flags,
                              MigrationPlanAction action, MigrationPlanReason reason,
                              boolean selected, boolean executable, boolean blocked,
                              String description, LocalDateTime installedOn, Long executionTime,
                              String checksum, String checksumVersion, String errorCode,
                              String errorMessage, List<MigrationProblemCode> problemCodes,
                              List<RepairOption.Kind> repairActions, List<MigrationChangePlan> changes) {
        if (StringHelper.isBlank(version)) {
            throw new IllegalArgumentException("a plan entry needs a version key");
        }
        if (state == null || action == null || reason == null) {
            throw new IllegalArgumentException("a plan entry needs a state, an action and a reason: " + version);
        }
        this.version = version;
        this.type = type;
        this.state = state;
        this.ledgerState = ledgerState;
        this.applied = applied;
        this.flags = Collections.unmodifiableList(new ArrayList<>(flags == null ? List.of() : flags));
        this.action = action;
        this.reason = reason;
        this.selected = selected;
        this.executable = executable;
        this.blocked = blocked;
        this.description = description;
        this.installedOn = installedOn;
        this.executionTime = executionTime;
        this.checksum = checksum;
        this.checksumVersion = checksumVersion;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.problemCodes = Collections.unmodifiableList(
                new ArrayList<>(problemCodes == null ? List.of() : problemCodes));
        this.repairActions = Collections.unmodifiableList(
                new ArrayList<>(repairActions == null ? List.of() : repairActions));
        this.changes = Collections.unmodifiableList(new ArrayList<>(changes == null ? List.of() : changes));
        this.wouldSkip = false;
        this.wouldMarkRan = false;
        this.equivalenceDomain = null;
        this.equivalenceReason = null;
    }

    private MigrationPlanEntry(MigrationPlanEntry base, boolean wouldSkip, boolean wouldMarkRan,
                               MigrationEquivalenceDomain equivalenceDomain,
                               MigrationEquivalenceReason equivalenceReason) {
        this.version = base.version;
        this.type = base.type;
        this.state = base.state;
        this.ledgerState = base.ledgerState;
        this.applied = base.applied;
        this.flags = base.flags;
        this.action = base.action;
        this.reason = base.reason;
        this.selected = base.selected;
        this.executable = base.executable;
        this.blocked = base.blocked;
        this.description = base.description;
        this.installedOn = base.installedOn;
        this.executionTime = base.executionTime;
        this.checksum = base.checksum;
        this.checksumVersion = base.checksumVersion;
        this.errorCode = base.errorCode;
        this.errorMessage = base.errorMessage;
        this.problemCodes = base.problemCodes;
        this.repairActions = base.repairActions;
        this.changes = base.changes;
        this.wouldSkip = wouldSkip;
        this.wouldMarkRan = wouldMarkRan;
        this.equivalenceDomain = equivalenceDomain;
        this.equivalenceReason = equivalenceReason;
    }

    public String getVersion() {
        return version;
    }

    public MigrationInfoEntry.Type getType() {
        return type;
    }

    public MigrationInfoState getState() {
        return state;
    }

    /** The raw ledger token, or {@code null} when the version has no history row. */
    public String getLedgerState() {
        return ledgerState;
    }

    public boolean isApplied() {
        return applied;
    }

    public List<String> getFlags() {
        return flags;
    }

    public MigrationPlanAction getAction() {
        return action;
    }

    public MigrationPlanReason getReason() {
        return reason;
    }

    /** Whether the single selection would run this version. */
    public boolean isSelected() {
        return selected;
    }

    /** Whether the command could really execute this version now. */
    public boolean isExecutable() {
        return executable;
    }

    /** Whether a blocking problem (global or of this version) applies. */
    public boolean isBlocked() {
        return blocked;
    }

    public String getDescription() {
        return description;
    }

    public LocalDateTime getInstalledOn() {
        return installedOn;
    }

    public Long getExecutionTime() {
        return executionTime;
    }

    public String getChecksum() {
        return checksum;
    }

    public String getChecksumVersion() {
        return checksumVersion;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    /** The same entry with the preview-enriched change list (the SQL preview owns it). */
    public MigrationPlanEntry withChanges(List<MigrationChangePlan> newChanges) {
        return new MigrationPlanEntry(version, type, state, ledgerState, applied, flags, action,
                reason, selected, executable, blocked, description, installedOn, executionTime,
                checksum, checksumVersion, errorCode, errorMessage, problemCodes, repairActions,
                newChanges);
    }

    /**
     * The dry-run outcome of the entry (plan D4/D12): the guard-driven skip marker, the
     * precondition {@code MARK_RAN} marker and the equivalence domain. A plain plan entry
     * never carries any of them.
     */
    public MigrationPlanEntry withDryRunOutcome(boolean wouldSkip, boolean wouldMarkRan,
                                                MigrationEquivalenceDomain equivalenceDomain,
                                                MigrationEquivalenceReason equivalenceReason) {
        return new MigrationPlanEntry(this, wouldSkip, wouldMarkRan, equivalenceDomain,
                equivalenceReason);
    }

    public boolean isWouldSkip() {
        return wouldSkip;
    }

    public boolean isWouldMarkRan() {
        return wouldMarkRan;
    }

    public MigrationEquivalenceDomain getEquivalenceDomain() {
        return equivalenceDomain;
    }

    public MigrationEquivalenceReason getEquivalenceReason() {
        return equivalenceReason;
    }

    /** The problems of this version, in the judge priority order (references, not copies). */
    public List<MigrationProblemCode> getProblemCodes() {
        return problemCodes;
    }

    public List<RepairOption.Kind> getRepairActions() {
        return repairActions;
    }

    /** The declared metadata of every change, in changeset order. */
    public List<MigrationChangePlan> getChanges() {
        return changes;
    }

    /**
     * The fixed JSON shape of D6: every key is always present, a missing value is
     * {@code null} or an empty list. {@code installedOn} is a ledger wall-clock column and
     * is encoded in ISO-8601 UTC after being interpreted in the command's platform time
     * zone (M11). The entry carries no before-image content and no data value.
     */
    public java.util.Map<String, Object> toJsonMap(java.time.ZoneId zone) {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("version", version);
        map.put("type", type == null ? null : type.name());
        map.put("state", state.name());
        map.put("ledgerState", ledgerState);
        map.put("applied", applied);
        map.put("flags", new ArrayList<>(flags));
        map.put("action", action.name());
        map.put("reason", reason.name());
        map.put("selected", selected);
        map.put("executable", executable);
        map.put("wouldSkip", wouldSkip);
        map.put("wouldMarkRan", wouldMarkRan);
        map.put("equivalenceDomain", equivalenceDomain == null ? null : equivalenceDomain.name());
        map.put("equivalenceReason", equivalenceReason == null ? null : equivalenceReason.name());
        map.put("description", description);
        map.put("installedOn", MigrationJson.formatLedgerTime(installedOn, zone));
        map.put("executionTime", executionTime);
        map.put("checksum", checksum);
        map.put("checksumVersion", checksumVersion);
        map.put("errorCode", errorCode);
        map.put("errorMessage", errorMessage);
        List<String> codes = new ArrayList<>(problemCodes.size());
        for (MigrationProblemCode code : problemCodes) {
            codes.add(code.name());
        }
        map.put("problemCodes", codes);
        List<String> actions = new ArrayList<>(repairActions.size());
        for (RepairOption.Kind repairAction : repairActions) {
            actions.add(repairAction.name());
        }
        map.put("repairActions", actions);
        List<java.util.Map<String, Object>> jsonChanges = new ArrayList<>(changes.size());
        for (MigrationChangePlan change : changes) {
            jsonChanges.add(change.toJsonMap());
        }
        map.put("changes", jsonChanges);
        return map;
    }

    /**
     * One text line: version / type / state / action / reason / executable / flags /
     * description / problems.
     */
    public String toText() {
        StringBuilder line = new StringBuilder();
        line.append(version)
                .append(' ').append(type)
                .append(' ').append(state)
                .append(" action=").append(action)
                .append(" reason=").append(reason)
                .append(" executable=").append(executable)
                .append(" selected=").append(selected);
        if (!flags.isEmpty()) {
            line.append(" flags=").append(String.join(",", flags));
        }
        if (description != null) {
            line.append(" description=").append(description);
        }
        if (!problemCodes.isEmpty()) {
            line.append(" problems=").append(problemCodes);
        }
        if (equivalenceDomain != null) {
            line.append(" equivalence=").append(equivalenceDomain);
            if (equivalenceReason != null) {
                line.append('(').append(equivalenceReason).append(')');
            }
        }
        if (wouldMarkRan) {
            line.append(" wouldMarkRan=true");
        }
        if (wouldSkip) {
            line.append(" wouldSkip=true");
        }
        return line.toString();
    }

    @Override
    public String toString() {
        return toText();
    }
}
