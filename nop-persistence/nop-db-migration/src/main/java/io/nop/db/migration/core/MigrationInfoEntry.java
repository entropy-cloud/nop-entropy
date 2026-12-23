/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One derived row of {@code info} (plan D4, design 04 §7.2): a version key with its display
 * state, the raw ledger evidence and the flags that explain the state.
 *
 * <p>Nothing here is stored: the display state is derived from the resolved migration set
 * and the ledger row, and the ledger's own token is kept verbatim in {@link #getLedgerState()}
 * so a derived state never hides the evidence it came from. The entry carries no
 * before-image content and no data value.</p>
 */
public final class MigrationInfoEntry {

    /** What the version key comes from: a migration file, or the ledger only. */
    public enum Type {
        VERSIONED,
        REPEATABLE,
        LEDGER_ONLY
    }

    // flag tokens of the fixed flag list
    public static final String FLAG_FAKE = "fake";
    public static final String FLAG_BASELINE = "baseline";
    public static final String FLAG_MARKED_RAN = "markedRan";
    public static final String FLAG_IGNORED = "ignored";
    public static final String FLAG_OUT_OF_ORDER = "outOfOrder";
    public static final String FLAG_OUT_OF_ORDER_EXECUTED = "outOfOrderExecuted";
    public static final String FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN = "outOfOrderExecutedUnknown";
    public static final String FLAG_ROLLING_BACK = "rollingBack";

    private final String version;
    private final Type type;
    private final MigrationInfoState state;
    private final String ledgerState;
    private final boolean applied;
    private final List<String> flags;
    private final LocalDateTime installedOn;
    private final Long executionTime;
    private final String description;
    private final String checksum;
    private final String checksumVersion;
    private final String errorCode;
    private final String errorMessage;
    private final List<RepairOption.Kind> repairActions;

    public MigrationInfoEntry(String version, Type type, MigrationInfoState state,
                              NopDbMigrationHistory row, List<String> flags,
                              LocalDateTime installedOn, String description,
                              List<RepairOption.Kind> repairActions) {
        if (StringHelper.isBlank(version)) {
            throw new IllegalArgumentException("an info entry needs a version key");
        }
        if (type == null || state == null) {
            throw new IllegalArgumentException("an info entry needs a type and a state: " + version);
        }
        this.version = version;
        this.type = type;
        this.state = state;
        this.ledgerState = row == null ? null : row.getState();
        this.applied = row != null && LedgerStates.isApplied(row.getState());
        List<String> flagList = new ArrayList<>(flags == null ? List.of() : flags);
        Collections.sort(flagList);
        this.flags = Collections.unmodifiableList(flagList);
        this.installedOn = installedOn;
        this.executionTime = row == null ? null : row.getExecutionTime();
        this.description = description;
        this.checksum = row == null ? null : row.getChecksum();
        this.checksumVersion = row == null ? null : row.getChecksumVersion();
        this.errorCode = row == null ? null : row.getErrorCode();
        this.errorMessage = row == null ? null : row.getErrorMessage();
        this.repairActions = repairActions == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(repairActions));
    }

    public String getVersion() {
        return version;
    }

    public Type getType() {
        return type;
    }

    public MigrationInfoState getState() {
        return state;
    }

    /** The raw ledger token, or {@code null} when the version has no history row. */
    public String getLedgerState() {
        return ledgerState;
    }

    /** Whether the ledger row counts as applied (SUCCEEDED or MARKED_RAN). */
    public boolean isApplied() {
        return applied;
    }

    /** The sorted positive flags of this entry; empty when there is nothing to add. */
    public List<String> getFlags() {
        return flags;
    }

    public boolean hasFlag(String flag) {
        return flags.contains(flag);
    }

    public LocalDateTime getInstalledOn() {
        return installedOn;
    }

    public Long getExecutionTime() {
        return executionTime;
    }

    public String getDescription() {
        return description;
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

    /**
     * The repair actions the state exposes, in the single {@link RepairOption.Kind}
     * vocabulary (plan D8): the same decision table as {@code validate}, never a selection.
     * Empty for a state without a repair action.
     */
    public List<RepairOption.Kind> getRepairActions() {
        return repairActions;
    }

    /** The fixed JSON shape of one entry (D4): no before-image content and no data value. */
    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("version", version);
        map.put("type", type.name());
        map.put("state", state.name());
        map.put("ledgerState", ledgerState);
        map.put("applied", applied);
        map.put("flags", new ArrayList<>(flags));
        map.put("installedOn", installedOn == null ? null : installedOn.toString());
        map.put("executionTime", executionTime);
        map.put("description", description);
        map.put("checksum", checksum);
        map.put("checksumVersion", checksumVersion);
        map.put("errorCode", errorCode);
        map.put("errorMessage", errorMessage);
        List<String> actions = new ArrayList<>(repairActions.size());
        for (RepairOption.Kind action : repairActions) {
            actions.add(action.name());
        }
        map.put("repairActions", actions);
        return map;
    }

    @Override
    public String toString() {
        return version + " " + type + " " + state
                + (ledgerState == null ? "" : " (" + ledgerState + ")")
                + (flags.isEmpty() ? "" : " " + flags)
                + (repairActions.isEmpty() ? "" : " repair=" + repairActions);
    }
}
