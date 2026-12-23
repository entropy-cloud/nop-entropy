/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The read-only preview of a rollback command (plan D11): the same selection, precheck,
 * inverse generation and destructive computation as the real run, without executing
 * anything and without writing the ledger.
 *
 * <p>Unlike the real run it does not stop at the first blocking finding: every version and
 * every position gets an entry, and {@link #isExecutable()} is false when any entry or
 * version-level finding is blocking. A destructive inverse is only annotated (the preview
 * does not force {@code allow-destructive-rollback}); {@code problem} then says that the
 * real run would be rejected without the permission.</p>
 */
public final class RollbackPlan {

    /** One planned inverse operation (or one version-level failure when {@code position} is null). */
    public static final class Entry {
        private final String version;
        private final Integer forwardAttempt;
        private final Integer position;
        private final String forwardChangeId;
        private final String forwardChangeType;
        private final String forwardState;
        private final String inverseChangeId;
        private final String inverseChangeType;
        private final boolean destructive;
        private final String beforeImageStatus;
        private final String problem;

        public Entry(String version, Integer forwardAttempt, Integer position, String forwardChangeId,
                     String forwardChangeType, String forwardState, String inverseChangeId,
                     String inverseChangeType, boolean destructive, String beforeImageStatus,
                     String problem) {
            this.version = version;
            this.forwardAttempt = forwardAttempt;
            this.position = position;
            this.forwardChangeId = forwardChangeId;
            this.forwardChangeType = forwardChangeType;
            this.forwardState = forwardState;
            this.inverseChangeId = inverseChangeId;
            this.inverseChangeType = inverseChangeType;
            this.destructive = destructive;
            this.beforeImageStatus = beforeImageStatus;
            this.problem = problem;
        }

        public String getVersion() {
            return version;
        }

        public Integer getForwardAttempt() {
            return forwardAttempt;
        }

        /** The forward position, or {@code null} for a version-level entry. */
        public Integer getPosition() {
            return position;
        }

        public String getForwardChangeId() {
            return forwardChangeId;
        }

        public String getForwardChangeType() {
            return forwardChangeType;
        }

        /** The forward ledger state ({@code ALREADY_SATISFIED} positions execute nothing). */
        public String getForwardState() {
            return forwardState;
        }

        public String getInverseChangeId() {
            return inverseChangeId;
        }

        public String getInverseChangeType() {
            return inverseChangeType;
        }

        public boolean isDestructive() {
            return destructive;
        }

        /** The three-valued before-image header status, or {@code null} when not required. */
        public String getBeforeImageStatus() {
            return beforeImageStatus;
        }

        /** The blocking reason of this entry, or {@code null} when it is executable. */
        public String getProblem() {
            return problem;
        }

        public boolean isBlocking() {
            return problem != null;
        }

        @Override
        public String toString() {
            return "rollback-plan[version=" + version + ", position=" + position
                    + ", forward=" + forwardChangeId + "/" + forwardChangeType
                    + ", inverse=" + inverseChangeId + "/" + inverseChangeType
                    + ", destructive=" + destructive
                    + ", beforeImage=" + beforeImageStatus
                    + (problem == null ? "" : ", problem=" + problem) + ']';
        }
    }

    private final List<Entry> entries;
    private final List<String> findings;
    private final List<String> notes;

    public RollbackPlan(List<Entry> entries, List<String> findings) {
        this(entries, findings, Collections.emptyList());
    }

    /**
     * @param notes non-blocking observations (excluded baseline rows, skipped
     *              {@code ALREADY_SATISFIED} positions) that the command still reports
     */
    public RollbackPlan(List<Entry> entries, List<String> findings, List<String> notes) {
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
        this.findings = Collections.unmodifiableList(new ArrayList<>(findings));
        this.notes = Collections.unmodifiableList(new ArrayList<>(notes));
    }

    public static RollbackPlan empty() {
        return new RollbackPlan(Collections.emptyList(), Collections.emptyList());
    }

    public List<Entry> getEntries() {
        return entries;
    }

    /** Version-level blocking findings that have no position entry (selection, state gate). */
    public List<String> getFindings() {
        return findings;
    }

    /** Non-blocking observations of the preview; they never change {@link #isExecutable()}. */
    public List<String> getNotes() {
        return notes;
    }

    public boolean isExecutable() {
        if (!findings.isEmpty()) {
            return false;
        }
        for (Entry entry : entries) {
            if (entry.isBlocking()) {
                return false;
            }
        }
        return true;
    }

    /** Whether the plan is destructive and the context did not authorize it. */
    public boolean isDestructiveNotAllowed() {
        for (Entry entry : entries) {
            if (entry.isDestructive()) {
                return true;
            }
        }
        return false;
    }
}
