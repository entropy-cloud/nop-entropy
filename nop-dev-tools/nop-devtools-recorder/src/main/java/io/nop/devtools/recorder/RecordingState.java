/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

/**
 * 录制会话状态机（plan 2598 Phase 3）。
 *
 * <pre>
 *   ACTIVE ──stop──▶ DRAINING ──drain 完成/超期──▶ SEALED ──export──▶ EXPORTED
 *     │                   │                          │
 *     ├──abort────────────┴──────────────────────────┴──▶ ABORTED
 *     ├──onSessionEnded（孤儿，grace=0）─────────────────▶ ABORTED / SEALED
 *     └──detach（FT4.4 宽限开启）──▶ GRACE ──resume──▶ ACTIVE
 *                                      ├──宽限到期──▶ ABORTED（grace-expired）
 *                                      └──stop──▶ DRAINING（既有 drain 语义）
 *   SEALED ──sealedRetentionMs 超期──▶ EXPIRED
 * </pre>
 *
 * <p>合法迁移集中在 {@link #canTransitionTo(RecordingState)}，非法迁移一律
 * {@code ERR_DEVTOOLS_RECORDER_INVALID_STATE} 而非静默接受。
 */
public enum RecordingState {
    ACTIVE,
    /** FT4.4（plan 2606）：断连宽限——WS detach 后宽限内可 resume 回 ACTIVE。 */
    GRACE,
    DRAINING,
    SEALED,
    EXPORTED,
    ABORTED,
    EXPIRED;

    public boolean isTerminal() {
        return this == EXPORTED || this == ABORTED || this == EXPIRED;
    }

    public boolean canTransitionTo(RecordingState target) {
        switch (this) {
            case ACTIVE:
                return target == DRAINING || target == ABORTED || target == SEALED || target == GRACE;
            case GRACE:
                // FT4.4：resume 回 ACTIVE；宽限到期 ABORTED；显式 stop 走既有 DRAINING drain
                return target == ACTIVE || target == ABORTED || target == DRAINING || target == SEALED;
            case DRAINING:
                return target == SEALED || target == ABORTED;
            case SEALED:
                return target == EXPORTED || target == ABORTED || target == EXPIRED;
            default:
                return false;
        }
    }
}
