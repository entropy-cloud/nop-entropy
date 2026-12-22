/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.commons.util.StringHelper;

/**
 * One guard result plus the evidence needed to report it (D5).
 *
 * <p>The result is one of the four {@link GuardResult} values; there is no
 * fifth value and no "not evaluated" value ("no guard" is
 * {@link GuardKind#NONE} on the declaration and is never evaluated). A
 * {@code CONFLICT} carries the expected and the actual observation because the
 * failure message must let a human adjudicate it.</p>
 */
public final class GuardOutcome {
    private final GuardResult result;
    private final String expected;
    private final String actual;

    private GuardOutcome(GuardResult result, String expected, String actual) {
        this.result = result;
        this.expected = expected;
        this.actual = actual;
    }

    /** The effect is not reached yet: the statements execute normally. */
    public static GuardOutcome unsatisfied() {
        return new GuardOutcome(GuardResult.UNSATISFIED, null, null);
    }

    /** The effect is already reached and proven equivalent: record ALREADY_SATISFIED, run nothing. */
    public static GuardOutcome satisfied(String evidence) {
        return new GuardOutcome(GuardResult.SATISFIED, null, evidence);
    }

    /**
     * The object exists but equivalence can not be proven (or the state is contradictory):
     * a typed failure, never an assumed success.
     */
    public static GuardOutcome conflict(String expected, String actual) {
        if (StringHelper.isBlank(expected) || StringHelper.isBlank(actual)) {
            throw new IllegalArgumentException("a CONFLICT guard must report expected and actual");
        }
        return new GuardOutcome(GuardResult.CONFLICT, expected, actual);
    }

    /**
     * Existence itself can not be decided (the platform interface is unsupported).
     * On the forward first execution this continues; a recovery/resume path must
     * never treat it as replayable (WI7 decision table).
     */
    public static GuardOutcome unknown(String reason) {
        return new GuardOutcome(GuardResult.UNKNOWN, null, reason);
    }

    public GuardResult getResult() {
        return result;
    }

    public String getExpected() {
        return expected;
    }

    public String getActual() {
        return actual;
    }

    @Override
    public String toString() {
        return "GuardOutcome{" + result + ", expected=" + expected + ", actual=" + actual + "}";
    }
}
