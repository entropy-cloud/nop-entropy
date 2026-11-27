/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.checkpoint.core;

import io.nop.stream.core.checkpoint.EpochManifest;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.StreamModelFingerprint;
import io.nop.stream.runtime.checkpoint.CheckpointCoordinator;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;

/**
 * WI11 (plan 2432): shared manifest-first restore gate — the validation half
 * of a durable-state rebuild, executed before any raw checkpoint-row restore.
 * Both driver-face entry points run it: the JobCoordinator failover rebuild
 * (LEADERSHIP_GRANT) and the JobCoordinatorMain launch path.
 *
 * <p>Sequence (WI10 6a semantics, plan 2426): read the latest durable epoch
 * manifest (missing → nothing to validate, raw path proceeds unchanged);
 * fail closed when the manifest carries a model fingerprint that this
 * coordinator cannot prove compatible (a missing fingerprint source counts as
 * unprovable); advance the epoch counter past the MANIFEST epoch
 * (monotonic-only, idempotent — closes the shadow window where the manifest
 * epoch exceeds the latest readable data epoch). The caller's raw
 * {@code restoreFromCheckpoint()} still runs afterwards to populate the
 * in-memory view.
 *
 * <p>Semantics ruling (plan 2432): on the launch path a gate failure THROWS —
 * the launch fails loud rather than silently fresh-starting against an
 * unprovable durable state.
 */
public final class RestoreGates {

    private RestoreGates() {
    }

    /**
     * Runs the manifest-first validation gate. Throws
     * {@link StreamException}{@code (ERR_STREAM_INVALID_STATE)} when the gate
     * fails closed (fingerprint mismatch or unprovable compatibility).
     */
    public static void applyManifestGate(CheckpointCoordinator coordinator, String jobId) throws Exception {
        EpochManifest gateManifest = coordinator.restoreLatestEpochManifest();
        if (gateManifest == null) {
            return;
        }
        StreamModelFingerprint carried = gateManifest.getStreamModelFingerprint();
        if (carried != null) {
            StreamModelFingerprint current = coordinator.getCurrentFingerprint();
            if (current == null || !carried.isCompatibleWith(current)) {
                throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                        "Restore gate rejected: durable epoch manifest "
                                + gateManifest.getEpochId() + " for job " + jobId
                                + " carries a stream-model fingerprint that this "
                                + "coordinator cannot prove compatible (carried="
                                + carried + ", current=" + current
                                + "). Restore via a fingerprint-capable entry "
                                + "or regenerate the job.");
            }
        }
        applyIrFingerprintGate(gateManifest, coordinator, jobId);
        coordinator.advanceCheckpointIdCounterAfterRestore(gateManifest.getEpochId());
    }

    /**
     * WI4 (graph-ir roadmap): IR fingerprint v2 gate — structural compatibility
     * on the GraphIR hash face (design §3.3). Absent on legacy manifests →
     * skipped (the v1 gate above still applies). Carried-but-no-current means
     * the job was rebuilt off the IR path and can no longer prove structural
     * compatibility — fail fast with the structural diff summary.
     *
     * <p>WI6 BLK-02: extracted as the SHARED IR gate — the coordinator failover
     * path ({@link #applyManifestGate}) and the local checkpointed entry
     * ({@code GraphModelCheckpointExecutor.restoreFromCheckpoint}) both run it,
     * so a same-jobId/different-topology restart is rejected typed on every
     * entry instead of silently inheriting the durable state.
     */
    public static void applyIrFingerprintGate(EpochManifest gateManifest,
                                              CheckpointCoordinator coordinator,
                                              String jobId) {
        io.nop.stream.core.model.graph.GraphIRFingerprint carriedIr =
                gateManifest.getGraphIRFingerprint();
        if (carriedIr == null) {
            return;
        }
        io.nop.stream.core.model.graph.GraphIRFingerprint currentIr =
                coordinator.getGraphIRFingerprint();
        if (currentIr == null || !carriedIr.isCompatibleWith(currentIr)) {
            String structuralDiff = currentIr == null
                    ? "this coordinator carries no IR fingerprint (job rebuilt off "
                      + "the IR path) — compatibility cannot be proven"
                    : carriedIr.diffSummary(currentIr);
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "IR restore gate rejected: durable epoch manifest "
                            + gateManifest.getEpochId() + " for job " + jobId
                            + " carries IR fingerprint " + carriedIr
                            + " incompatible with the current job "
                            + "(current=" + currentIr + "). Structural diff: "
                            + structuralDiff
                            + ". Restore requires an explicitly migrated job definition.");
        }
    }
}
