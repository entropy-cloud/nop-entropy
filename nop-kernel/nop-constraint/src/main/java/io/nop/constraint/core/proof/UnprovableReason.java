/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

/**
 * Closed set of reasons why a proof target cannot be proven
 * (design {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 4).
 *
 * <p>An {@code UNPROVABLE} result is never a truth value: it must not be treated as satisfied or
 * violated by any consumer.</p>
 */
public enum UnprovableReason {
    MISSING_PARAM, MISSING_DOMAIN, DYNAMIC_SCHEMA, UNSUPPORTED_CONSTRUCT, UNSUPPORTED_EXPR,
    MISSING_FACT, BOUND_EXCEEDED, TIMEOUT, ENGINE_ERROR, WITNESS_REPLAY_FAILED,
    COMMON_WITNESS_UNAVAILABLE
}
