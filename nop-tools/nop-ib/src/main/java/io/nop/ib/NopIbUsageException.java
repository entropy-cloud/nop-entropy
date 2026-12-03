package io.nop.ib;

/**
 * Explicit usage/configuration error carrying CLI exit code 3 / HTTP 400
 * semantics (DF-17 / ARCH-06). Replaces overloading generic
 * {@link IllegalArgumentException} for protocol control flow so unexpected
 * library IAEs are never misclassified as user usage errors.
 */
public class NopIbUsageException extends NopIbException {
    public NopIbUsageException(String message) {
        super(message);
    }

    public NopIbUsageException(String message, Throwable cause) {
        super(message, cause);
    }
}
