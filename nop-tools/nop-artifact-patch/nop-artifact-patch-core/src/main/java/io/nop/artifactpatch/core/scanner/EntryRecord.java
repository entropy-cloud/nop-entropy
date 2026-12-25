package io.nop.artifactpatch.core.scanner;

/**
 * One normalized zip/jar entry (design §3.1 EntryRecord).
 *
 * @param path          normalized entry name (never unsafe; directories excluded)
 * @param isNested      true when the entry is recognized as a nested container
 * @param rawSha256     SHA-256 of the entry's uncompressed bytes (hex64)
 * @param logical       for FILE entries equals rawSha256; for NESTED entries the
 *                      child container's logical digest (hex64)
 * @param size          uncompressed byte count (counted, not header-claimed)
 * @param compressedSize compressed byte count
 * @param method        {@link java.util.zip.ZipEntry#STORED} or {@link java.util.zip.ZipEntry#DEFLATED}
 */
public record EntryRecord(String path, boolean isNested, String rawSha256, String logical,
        long size, long compressedSize, int method) {
}
