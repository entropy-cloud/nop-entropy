/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One structured problem of {@code validate} (plan D1/D2): the problem code, its severity,
 * the version it belongs to (nullable for ledger/global problems), a stable message, the
 * per-version detail, the evidence source and the repair actions the problem exposes.
 *
 * <p>A problem is not an exception and not a command failure: a WARN problem never fails the
 * command, and an ERROR problem is reported through the {@link MigrationValidationResult}
 * instead of being thrown.</p>
 */
public final class MigrationProblem {

    /** Problem severity; independent of the precondition {@code INFO} / {@code WARN}. */
    public enum Severity {
        ERROR,
        WARN
    }

    /** Where the evidence of a problem comes from. */
    public enum Source {
        LEDGER,
        MODEL,
        CONFIG
    }

    /**
     * Display order and action priority in one comparator: version ascending (the migration
     * version comparator, so a repeatable version sorts last), then the declaration order of
     * the problem code. The first problem of a version owns the primary action.
     */
    public static final Comparator<MigrationProblem> ORDER =
            Comparator.comparing(MigrationProblem::getVersion, MigrationVersionComparator::compareVersions)
                    .thenComparingInt(problem -> problem.getCode().ordinal());

    private final MigrationProblemCode code;
    private final Severity severity;
    private final String version;
    private final String message;
    private final String detail;
    private final Source source;
    private final List<RepairOption.Kind> repairActions;

    public MigrationProblem(MigrationProblemCode code, Severity severity, String version,
                            String message, String detail, Source source,
                            List<RepairOption.Kind> repairActions) {
        if (code == null || severity == null || source == null) {
            throw new IllegalArgumentException("a problem needs a code, a severity and a source");
        }
        if (StringHelper.isBlank(message)) {
            throw new IllegalArgumentException("a problem needs a non-empty message: " + code);
        }
        this.code = code;
        this.severity = severity;
        this.version = version;
        this.message = message;
        this.detail = detail;
        this.source = source;
        this.repairActions = repairActions == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(repairActions));
    }

    public MigrationProblemCode getCode() {
        return code;
    }

    public Severity getSeverity() {
        return severity;
    }

    /** The version key, or {@code null} for a ledger/global problem. */
    public String getVersion() {
        return version;
    }

    public String getMessage() {
        return message;
    }

    public String getDetail() {
        return detail;
    }

    public Source getSource() {
        return source;
    }

    /**
     * The repair actions this problem exposes, in the single {@link RepairOption.Kind}
     * vocabulary. Empty means "no repair action": the detail names the next step instead.
     */
    public List<RepairOption.Kind> getRepairActions() {
        return repairActions;
    }

    public boolean isError() {
        return severity == Severity.ERROR;
    }

    /** The stable JSON shape of one problem (D2): no before-image content and no data value. */
    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("code", code.name());
        map.put("severity", severity.name());
        map.put("version", version);
        map.put("message", message);
        map.put("detail", detail);
        map.put("source", source.name());
        List<String> actions = new ArrayList<>(repairActions.size());
        for (RepairOption.Kind action : repairActions) {
            actions.add(action.name());
        }
        map.put("repairActions", actions);
        return map;
    }

    @Override
    public String toString() {
        return "[" + severity + "] " + code
                + (version == null ? "" : " version=" + version)
                + (detail == null ? "" : " detail=" + detail);
    }
}
