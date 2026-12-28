/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import java.util.Objects;

/**
 * Result of a {@code FactCall}/{@code FactBool} against {@link IFactResolver}. Only
 * {@link Status#VALUE} carries a usable value; every other status maps to the four-valued UNKNOWN in
 * the engine — it is neither missing nor false (design
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 4.4).
 */
public final class FactResult {

    public enum Status {
        VALUE, MISSING, ERROR, PENDING, TIMEOUT, CANCELLED
    }

    private static final FactResult MISSING_RESULT = new FactResult(Status.MISSING, null);
    private static final FactResult ERROR_RESULT = new FactResult(Status.ERROR, null);
    private static final FactResult PENDING_RESULT = new FactResult(Status.PENDING, null);
    private static final FactResult TIMEOUT_RESULT = new FactResult(Status.TIMEOUT, null);
    private static final FactResult CANCELLED_RESULT = new FactResult(Status.CANCELLED, null);

    private final Status status;
    private final Object value;

    private FactResult(Status status, Object value) {
        this.status = status == null ? Status.ERROR : status;
        this.value = value;
    }

    public static FactResult value(Object value) {
        return new FactResult(Status.VALUE, value);
    }

    public static FactResult missing() {
        return MISSING_RESULT;
    }

    public static FactResult error() {
        return ERROR_RESULT;
    }

    public static FactResult pending() {
        return PENDING_RESULT;
    }

    public static FactResult timeout() {
        return TIMEOUT_RESULT;
    }

    public static FactResult cancelled() {
        return CANCELLED_RESULT;
    }

    public Status status() {
        return status;
    }

    /**
     * The fact value; only meaningful when {@link #status()} is {@link Status#VALUE}.
     */
    public Object value() {
        return value;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof FactResult))
            return false;
        FactResult other = (FactResult) o;
        return status == other.status && Objects.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, value);
    }

    @Override
    public String toString() {
        return "FactResult[" + status + (status == Status.VALUE ? ", value=" + value : "") + "]";
    }
}
