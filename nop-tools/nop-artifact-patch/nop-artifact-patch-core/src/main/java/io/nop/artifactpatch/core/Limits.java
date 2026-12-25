package io.nop.artifactpatch.core;

/**
 * Hard intake limits (design §8.4 defaults). Values may be lowered by
 * configuration; raising requires explicit user intent and must be recorded in
 * help text. Readers never trust zip header sizes — counted streams enforce
 * every number below.
 */
public final class Limits {
    /** Maximum nesting depth for container recursion. */
    public static final int MAX_DEPTH = 4;
    /** Maximum entry path length in bytes. */
    public static final int MAX_PATH_BYTES = 4096;
    /** Maximum entries per container. */
    public static final int MAX_ENTRIES = 200_000;
    /** Maximum uncompressed size of a single entry / blob (bytes). */
    public static final long MAX_ENTRY_UNCOMPRESSED = 1L << 30; // 1 GiB
    /** Maximum total uncompressed bytes per container scan. */
    public static final long MAX_TOTAL_UNCOMPRESSED = 16L * (1L << 30); // 16 GiB
    /** Maximum uncompressed/compressed ratio for a single entry. */
    public static final long MAX_COMPRESSION_RATIO = 1000;
    /** Maximum manifest bytes. */
    public static final long MAX_MANIFEST_BYTES = 32L << 20; // 32 MiB
    /** Maximum patch container bytes. */
    public static final long MAX_PATCH_BYTES = 8L * (1L << 30); // 8 GiB
    /** Maximum JSON nesting depth. */
    public static final int MAX_JSON_DEPTH = 64;

    private Limits() {
    }
}
