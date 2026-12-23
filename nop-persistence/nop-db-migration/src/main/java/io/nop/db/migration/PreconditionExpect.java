/**
 * Copyright (c) 2017-2024 nop Commerce (c) 2025
 */
package io.nop.db.migration;

/**
 * Precondition expectation enum
 */
public enum PreconditionExpect {
    EXISTS,
    NOT_EXISTS;

    /**
     * Applies the expectation to a raw probe result: {@code NOT_EXISTS} is the
     * negation of the same probe, never a second query.
     */
    public boolean test(boolean probe) {
        return this == NOT_EXISTS ? !probe : probe;
    }

    /**
     * The declared expectation, with {@code null} interpreted as {@code EXISTS}
     * (the evaluator owns the default; the model keeps null so the checksum does not
     * change for files that omit the attribute).
     */
    public static boolean test(PreconditionExpect expect, boolean probe) {
        return expect == null ? probe : expect.test(probe);
    }
}
