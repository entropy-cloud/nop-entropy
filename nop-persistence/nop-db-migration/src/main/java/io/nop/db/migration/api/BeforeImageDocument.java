/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The versioned, self-describing before-image document stored in the ledger content
 * column (plan D4/D5).
 *
 * <p>The document carries its identity and payload (structure aspects, data rows) only.
 * The three-valued status, the captured aspects and the reason are the small header
 * columns and therefore the single source of truth; a document that repeats them must
 * agree with the columns ({@link #matchesHeader(String, String, String)}), otherwise the
 * image is {@code UNREADABLE}.</p>
 *
 * <p>It never stores rendered SQL, only logical names and typed values, so an inverse can
 * be re-rendered for any target dialect. {@link #toString()} never prints content.</p>
 */
public final class BeforeImageDocument {

    private final int formatVersion;
    private final String version;
    private final int applyAttempt;
    private final String changeId;
    private final String changeType;
    private final List<BeforeImageAspect> aspects;
    private final BeforeImageData data;
    private final String declaredStatus;
    private final String declaredKind;
    private final String declaredReason;

    private BeforeImageDocument(Builder builder) {
        this.formatVersion = builder.formatVersion;
        this.version = Objects.requireNonNull(builder.version, "version");
        this.applyAttempt = builder.applyAttempt;
        this.changeId = Objects.requireNonNull(builder.changeId, "changeId");
        this.changeType = builder.changeType;
        this.aspects = Collections.unmodifiableList(new ArrayList<>(builder.aspects));
        this.data = builder.data;
        this.declaredStatus = builder.declaredStatus;
        this.declaredKind = builder.declaredKind;
        this.declaredReason = builder.declaredReason;
    }

    public static Builder newBuilder(int formatVersion, String version, int applyAttempt,
                                     String changeId, String changeType) {
        return new Builder(formatVersion, version, applyAttempt, changeId, changeType);
    }

    public int getFormatVersion() {
        return formatVersion;
    }

    public String getVersion() {
        return version;
    }

    public int getApplyAttempt() {
        return applyAttempt;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getChangeType() {
        return changeType;
    }

    public List<BeforeImageAspect> getAspects() {
        return aspects;
    }

    public BeforeImageData getData() {
        return data;
    }

    /** A status repeated inside the document, or {@code null} when it does not repeat it. */
    public String getDeclaredStatus() {
        return declaredStatus;
    }

    public String getDeclaredKind() {
        return declaredKind;
    }

    public String getDeclaredReason() {
        return declaredReason;
    }

    public BeforeImageAspect findAspect(String name) {
        for (BeforeImageAspect aspect : aspects) {
            if (aspect.getName().equals(name)) {
                return aspect;
            }
        }
        return null;
    }

    /**
     * The value of a captured aspect, or {@code null} when the aspect is missing or
     * unavailable. Use {@link #findAspect(String)} to distinguish the two cases.
     */
    public String aspectValue(String name) {
        BeforeImageAspect aspect = findAspect(name);
        return aspect == null || aspect.getStatus() != BeforeImageAspect.Status.CAPTURED
                ? null : aspect.getValue();
    }

    /**
     * Whether the header fields the document may repeat are equal to the ledger columns.
     * A document without repeated header fields always matches.
     */
    public boolean matchesHeader(String status, String kind, String reason) {
        return equalIfPresent(declaredStatus, status)
                && equalIfPresent(declaredKind, kind)
                && equalIfPresent(declaredReason, reason);
    }

    private static boolean equalIfPresent(String declared, String actual) {
        return declared == null || declared.equals(actual);
    }

    public boolean hasIdentity(String version, int applyAttempt, String changeId) {
        return this.version.equals(version) && this.applyAttempt == applyAttempt
                && this.changeId.equals(changeId);
    }

    @Override
    public String toString() {
        // identity and sizes only: never the aspects' data or the rows
        return "BeforeImageDocument{formatVersion=" + formatVersion + ", version=" + version
                + ", applyAttempt=" + applyAttempt + ", changeId=" + changeId
                + ", aspects=" + aspects.size() + ", rows="
                + (data == null ? 0 : data.getRowCount()) + '}';
    }

    public static final class Builder {
        private final int formatVersion;
        private final String version;
        private final int applyAttempt;
        private final String changeId;
        private final String changeType;
        private final List<BeforeImageAspect> aspects = new ArrayList<>();
        private BeforeImageData data;
        private String declaredStatus;
        private String declaredKind;
        private String declaredReason;

        private Builder(int formatVersion, String version, int applyAttempt, String changeId,
                        String changeType) {
            this.formatVersion = formatVersion;
            this.version = version;
            this.applyAttempt = applyAttempt;
            this.changeId = changeId;
            this.changeType = changeType;
        }

        public Builder aspect(BeforeImageAspect aspect) {
            this.aspects.add(aspect);
            return this;
        }

        public Builder aspects(List<BeforeImageAspect> aspects) {
            this.aspects.addAll(aspects);
            return this;
        }

        public Builder data(BeforeImageData data) {
            this.data = data;
            return this;
        }

        public Builder declaredHeader(String status, String kind, String reason) {
            this.declaredStatus = status;
            this.declaredKind = kind;
            this.declaredReason = reason;
            return this;
        }

        public BeforeImageDocument build() {
            return new BeforeImageDocument(this);
        }
    }
}
