package io.nop.db.migration.precondition;

/**
 * Structured outcome of one precondition checker: whether the condition holds plus an
 * optional message that becomes the diagnostic of a {@code CONTINUE} / {@code WARN}
 * action.
 *
 * <p>A checker never returns {@code null} and never converts an error into "not
 * satisfied": exceptions propagate unchanged, so an unavailable metadata source or a
 * broken EQL statement can never be swallowed by {@code onFail}.</p>
 */
public final class PreconditionCheckResult {

    private static final PreconditionCheckResult SATISFIED = new PreconditionCheckResult(true, null);

    private final boolean satisfied;
    private final String message;

    private PreconditionCheckResult(boolean satisfied, String message) {
        this.satisfied = satisfied;
        this.message = message;
    }

    public static PreconditionCheckResult satisfied() {
        return SATISFIED;
    }

    public static PreconditionCheckResult unsatisfied(String message) {
        return new PreconditionCheckResult(false, message);
    }

    public static PreconditionCheckResult of(boolean satisfied) {
        return satisfied ? SATISFIED : new PreconditionCheckResult(false, null);
    }

    public boolean isSatisfied() {
        return satisfied;
    }

    /**
     * Why the condition does not hold, or {@code null} when the checker gave no reason.
     */
    public String getMessage() {
        return message;
    }
}
