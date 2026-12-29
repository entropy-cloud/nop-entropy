/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.Set;

/**
 * Proof adapter SPI (roadmap WI7; design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} sections 4 and 5). A proof
 * adapter decides &mdash; from the obligation AST shape and the assumptions alone, never from a
 * kind or fragment name string &mdash; whether it can solve an obligation, and if so produces the
 * final {@link ProofResult} of the proof goal {@code forall p, x}.
 *
 * <p>Contract:</p>
 * <ul>
 *   <li>{@link #canSolve} is a pure capability decision by constructor class; an unsupported
 *       constructor answers {@code false} and {@link #solve} then answers
 *       {@code UNPROVABLE(UNSUPPORTED_CONSTRUCT)} &mdash; never a silent approximation.</li>
 *   <li>{@link #solve} answers {@code PROVED} only when the {@code p} and {@code x} dimensions are
 *       assumptions-constrained to finite enumerated sets and every enumerated point is
 *       {@code SATISFIED} or {@code NOT_APPLICABLE}; bounded or partial search answers only
 *       {@code VIOLATED} or {@code UNPROVABLE}.</li>
 *   <li>Every {@code VIOLATED} answer carries a replayable {@link Witness}; every
 *       {@code ProofResult} records assumptions, bounds, engine and engine version.</li>
 *   <li>Adapters never read XML, filter beans or QueryBeans; the obligation IR is the only
 *       semantic source.</li>
 * </ul>
 */
public interface ConstraintProofAdapter {

    /**
     * The capability decision for one obligation under the given assumptions: {@code true} only
     * when this adapter can produce a complete answer for the obligation's AST shape. Composites
     * require every child shape to be supported as well.
     */
    boolean canSolve(ConstraintObligation obligation, ProofAssumptions assumptions);

    /**
     * Solves the obligation for the proof goal {@code forall p, x} restricted by the assumptions
     * and the enumeration bounds. Never throws on proof content: failures travel as
     * {@code UNPROVABLE(reason)} results.
     */
    ProofResult solve(ConstraintObligation obligation, ProofAssumptions assumptions, ProofBounds bounds);

    /**
     * The set of obligation constructor classes this adapter supports directly. Registration is a
     * query only: it never changes the semantics of the {@link ConstraintObligationRegistry} or of
     * the lowerer.
     */
    Set<Class<? extends ConstraintObligation>> supportedConstructors();
}
