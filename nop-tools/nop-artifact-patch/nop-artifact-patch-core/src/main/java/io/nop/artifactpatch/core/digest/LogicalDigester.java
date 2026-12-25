package io.nop.artifactpatch.core.digest;

import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.EntryRecord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * {@code nop-jar-logical-v1} identity computation (design §3.2, §4.4). Pure
 * function over a normalized {@link ContainerView}; no option can change the
 * recursion or the digest input — identity is intrinsic (design D2).
 */
public final class LogicalDigester {
    public static final String LOGICAL_MODEL = "nop-jar-logical-v1";
    public static final String SET_MODEL = "nop-jar-set-v1";

    private static final byte FILE_KIND = 0x01;
    private static final byte NESTED_KIND = 0x02;

    private LogicalDigester() {
    }

    /**
     * Container logical digest: domain separator, then for each entry sorted by
     * UTF-8 name: u32be(nameLen) || name || kind byte || 32 raw digest bytes.
     */
    public static String containerLogical(ContainerView view) {
        MessageDigest h = sha256();
        h.update(LOGICAL_MODEL.getBytes(StandardCharsets.UTF_8));
        h.update((byte) 0x00);
        for (EntryRecord e : view.byName().values()) {
            byte[] name = e.path().getBytes(StandardCharsets.UTF_8);
            u32be(h, name.length);
            h.update(name);
            h.update(e.isNested() ? NESTED_KIND : FILE_KIND);
            byte[] logical = hexToBytes(e.logical());
            if (logical.length != 32)
                throw new IllegalStateException("logical digest must be 32 bytes: " + e.path());
            h.update(logical);
        }
        return bytesToHex(h.digest());
    }

    /**
     * Set digest over top-level artifacts (design §4.4). Each contribution:
     * u32be(idLen) || id || u32be(pathLen) || path || u32be(kindLen) || kind ||
     * u32be(layoutLen) || layout || 32 raw logical bytes.
     *
     * @param artifacts the side's artifact contributions in sorted-by-id order
     */
    public static String setDigest(Iterable<SetMember> members) {
        MessageDigest h = sha256();
        h.update(SET_MODEL.getBytes(StandardCharsets.UTF_8));
        h.update((byte) 0x00);
        for (SetMember m : members) {
            putString(h, m.id());
            putString(h, m.path());
            putString(h, m.kind());
            putString(h, m.layout());
            byte[] logical = hexToBytes(m.logicalSha256());
            if (logical.length != 32)
                throw new IllegalStateException("set member logical must be 32 bytes: " + m.id());
            h.update(logical);
        }
        return bytesToHex(h.digest());
    }

    /** One top-level artifact contribution to {@link #setDigest}. */
    public record SetMember(String id, String path, String kind, String layout, String logicalSha256) {
    }

    private static void putString(MessageDigest h, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        u32be(h, b.length);
        h.update(b);
    }

    private static void u32be(MessageDigest h, int v) {
        h.update((byte) (v >>> 24));
        h.update((byte) (v >>> 16));
        h.update((byte) (v >>> 8));
        h.update((byte) v);
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 missing", e);
        }
    }

    public static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes)
            sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        return sb.toString();
    }

    public static byte[] hexToBytes(String hex) {
        if (hex.length() % 2 != 0)
            throw new IllegalArgumentException("odd hex length");
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }
}
