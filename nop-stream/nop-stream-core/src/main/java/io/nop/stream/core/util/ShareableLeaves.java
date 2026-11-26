/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.stream.core.util;

import java.io.Serializable;

import io.nop.stream.core.common.functions.RichFunction;

/**
 * The explicit whitelist of the shareable-leaf carve-out, transferred verbatim
 * from plan 2511 adjudication ② §3.2 (normative source): a compiled XLang eval
 * function — NOT user-serializable, NOT a RichFunction (no udf lifecycle
 * state), and defined by the {@code io.nop.xlang} engine (whose compiled
 * functions are immutable executables over caller-provided scopes). Such leaves
 * may be shared across subtasks by reference; everything else that is not
 * declared shareable keeps failing typed — there is no general silent sharing
 * fallback.
 */
public final class ShareableLeaves {

    private ShareableLeaves() {
    }

    public static boolean isShareableCompiledXlangFunction(Object o) {
        return o instanceof io.nop.core.lang.eval.IEvalFunction
                && !(o instanceof Serializable)
                && !(o instanceof RichFunction)
                && o.getClass().getName().startsWith("io.nop.xlang.");
    }

    /**
     * The single shared predicate for "this user function declares subtask-sharing
     * semantics" (WI5): explicit {@code @Shareable} annotation (declaration-trust:
     * a stateful RichFunction annotated {@code @Shareable} shares ONE instance and
     * its {@code getRuntimeContext()} slot — unsupported at parallelism > 1) OR a
     * shareable compiled-XLang leaf. Both consumers of the fail-closed RichFunction
     * gate (ProcessOperator.provider, StreamJobBuilder process branch) MUST use this
     * one predicate so the two gates cannot disagree (E3 R1 Major-2).
     */
    public static boolean declaresSharedSemantics(Object o) {
        return o != null && (o.getClass().isAnnotationPresent(
                io.nop.stream.core.operators.Shareable.class)
                || isShareableCompiledXlangFunction(o));
    }
}
