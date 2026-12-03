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
    /** Fallback Maven delegation timeout exit code. */
    public static final int EXIT_MAVEN_TIMEOUT = 75;
    /** @deprecated Use {@link #EXIT_MAVEN_TIMEOUT}; file locks were abolished. */
    @Deprecated
    public static final int EXIT_LOCK_TIMEOUT = EXIT_MAVEN_TIMEOUT;

    private IbRuntimeConstants() {
    }
}
