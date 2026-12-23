package io.nop.db.migration.precondition;

import io.nop.db.migration.PreconditionOnFail;

/**
 * One failing node that contributes to an unsatisfied root, with the effective
 * {@code onFail} action and a message for the diagnostic / error.
 */
public final class PreconditionFailure {

    private final String id;
    private final String type;
    private final PreconditionOnFail onFail;
    private final String message;

    public PreconditionFailure(String id, String type, PreconditionOnFail onFail, String message) {
        this.id = id;
        this.type = type;
        this.onFail = onFail;
        this.message = message;
    }

    public String getId() {
        return id;
    }

    public String getType() {
        return type;
    }

    public PreconditionOnFail getOnFail() {
        return onFail;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return "PreconditionFailure{id=" + id + ", type=" + type + ", onFail=" + onFail + '}';
    }
}
