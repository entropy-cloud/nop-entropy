/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

/**
 * Marker supertype of proof witnesses (ground value + variable assignment, design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6). WI8 freezes the
 * type slot so {@link BranchStatus} and {@link ProofResult} are typed; the concrete witness
 * records are WI7 proof-adapter deliverables and must implement this interface instead of
 * redefining the field positions.
 */
public interface Witness {
}
