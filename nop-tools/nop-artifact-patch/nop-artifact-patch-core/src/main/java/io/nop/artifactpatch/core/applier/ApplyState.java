package io.nop.artifactpatch.core.applier;

/**
 * Per-artifact state machine outcomes (design §7.2). CONFLICT_EXACT and
 * BASE_REBUILT only occur in exact mode.
 */
public enum ApplyState {
    ALREADY_APPLIED, NEEDS_APPLY, NEW, CONFLICT, CONFLICT_EXACT, BASE_REBUILT
}
