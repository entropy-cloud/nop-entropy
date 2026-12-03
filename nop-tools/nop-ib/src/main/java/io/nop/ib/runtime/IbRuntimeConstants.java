package io.nop.ib.runtime;

/**
 * Shared runtime constants (version + CLI/service exit codes) in a leaf package
 * with zero internal {@code io.nop.ib.*} dependencies so {@code service},
 * {@code cli}, and {@code NopIbMain} stay strictly acyclic (DF-12 / ARCH-02).
 */
public final class IbRuntimeConstants {
    public static final String VERSION = "0.1.0";

    public static final int EXIT_OK = 0;
    public static final int EXIT_FAILED = 1;
    public static final int EXIT_FALLBACK_REJECTED = 2;
    public static final int EXIT_USAGE = 3;
    public static final int EXIT_PARTIAL = 6;
    /** Maven delegation timeout exit code (formerly lock timeout). */
    public static final int EXIT_LOCK_TIMEOUT = 75;

    private IbRuntimeConstants() {
    }
}
