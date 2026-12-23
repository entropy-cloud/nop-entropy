/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_PROBLEM_CODES;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;

/**
 * The read-only result of {@code validate} (plan D1/D2, design 04 §7.1): the ordered problem
 * list of one querySpace, its severity counts and the effective out-of-order policy.
 *
 * <p>The same structured model drives both outputs: {@link #toText()} is the line form and
 * {@link #toJson()} the JSON form, so the CLI never formats a second interpretation. The
 * result carries no before-image content and no data value.</p>
 */
public final class MigrationValidationResult {

    private final String querySpace;
    private final List<MigrationProblem> problems;
    private final MigrationOutOfOrderPolicy outOfOrderPolicy;

    public MigrationValidationResult(String querySpace, List<MigrationProblem> problems,
                                     MigrationOutOfOrderPolicy outOfOrderPolicy) {
        this.querySpace = querySpace;
        this.outOfOrderPolicy = outOfOrderPolicy == null
                ? MigrationOutOfOrderPolicy.DEFAULT : outOfOrderPolicy;
        List<MigrationProblem> ordered = new ArrayList<>(problems == null ? List.of() : problems);
        ordered.sort(MigrationProblem.ORDER);
        this.problems = Collections.unmodifiableList(ordered);
    }

    public String getQuerySpace() {
        return querySpace;
    }

    public List<MigrationProblem> getProblems() {
        return problems;
    }

    public MigrationOutOfOrderPolicy getOutOfOrderPolicy() {
        return outOfOrderPolicy;
    }

    public List<MigrationProblem> getProblems(MigrationProblemCode code) {
        List<MigrationProblem> selected = new ArrayList<>();
        for (MigrationProblem problem : problems) {
            if (problem.getCode() == code) {
                selected.add(problem);
            }
        }
        return selected;
    }

    public int getErrorCount() {
        int count = 0;
        for (MigrationProblem problem : problems) {
            if (problem.isError()) {
                count++;
            }
        }
        return count;
    }

    public int getWarningCount() {
        return problems.size() - getErrorCount();
    }

    public boolean hasErrors() {
        return getErrorCount() > 0;
    }

    /** Whether every ERROR problem has the given code (false for a clean result). */
    public boolean hasOnlyErrors(MigrationProblemCode code) {
        boolean any = false;
        for (MigrationProblem problem : problems) {
            if (!problem.isError()) {
                continue;
            }
            if (problem.getCode() != code) {
                return false;
            }
            any = true;
        }
        return any;
    }

    public boolean isClean() {
        return problems.isEmpty();
    }

    /**
     * The first problem of one version in priority order, or {@code null}. Its repair actions
     * are the primary actions of that version.
     */
    public MigrationProblem getPrimaryProblem(String version) {
        for (MigrationProblem problem : problems) {
            if (problem.getVersion() == null ? version == null : problem.getVersion().equals(version)) {
                return problem;
            }
        }
        return null;
    }

    /** The problem codes of this result in priority order, without duplicates. */
    public List<MigrationProblemCode> getProblemCodes() {
        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationProblem problem : problems) {
            if (!codes.contains(problem.getCode())) {
                codes.add(problem.getCode());
            }
        }
        return codes;
    }

    /**
     * The blocking error of a writing command that re-runs this judgement in its lock
     * (plan D3): the aggregated problem codes travel as a parameter, so the migrate
     * precheck reports the same set the validate command shows.
     */
    public NopException toBlockingError() {
        return new NopException(ERR_DB_MIGRATION_VALIDATION_FAILED)
                .param(ARG_QUERY_SPACE, querySpace)
                .param(ARG_PROBLEM_CODES, getProblemCodes().toString());
    }

    /**
     * The line form: one {@code [SEVERITY] CODE version=... detail=... [actions=...]} line plus
     * the summary. The actions are the same decision-table result the JSON carries.
     */
    public String toText() {
        StringBuilder text = new StringBuilder();
        for (MigrationProblem problem : problems) {
            text.append('[').append(problem.getSeverity()).append("] ")
                    .append(problem.getCode());
            if (problem.getVersion() != null) {
                text.append(" version=").append(problem.getVersion());
            }
            if (problem.getDetail() != null) {
                text.append(" detail=").append(problem.getDetail());
            }
            if (!problem.getRepairActions().isEmpty()) {
                text.append(" actions=").append(problem.getRepairActions());
            }
            text.append('\n');
        }
        text.append("errors=").append(getErrorCount())
                .append(" warnings=").append(getWarningCount());
        return text.toString();
    }

    /** The fixed JSON shape of D2. */
    public String toJson() {
        return JsonTool.stringify(toJsonMap());
    }

    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("querySpace", querySpace);
        List<Map<String, Object>> entries = new ArrayList<>(problems.size());
        for (MigrationProblem problem : problems) {
            entries.add(problem.toJsonMap());
        }
        map.put("problems", entries);
        map.put("errorCount", getErrorCount());
        map.put("warningCount", getWarningCount());
        map.put("outOfOrderPolicy", outOfOrderPolicy.getToken());
        return map;
    }

    @Override
    public String toString() {
        return "MigrationValidationResult{querySpace=" + querySpace
                + ", errors=" + getErrorCount() + ", warnings=" + getWarningCount() + '}';
    }
}
