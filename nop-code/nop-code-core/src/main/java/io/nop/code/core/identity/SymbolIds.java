package io.nop.code.core.identity;

import io.nop.code.core.util.DigestHelper;

/**
 * Deterministic id derivation for symbols and edges.
 *
 * <p>{@code symbolId = sha256(indexId + ":" + symbolKey)[:36]} fits the existing
 * {@code codeId} domain (36 characters) and stays stable across rebuilds because
 * {@code indexId} is derived from the canonical project path. The hash is only the
 * <em>initial</em> id: uniqueness is enforced by {@code UNIQUE(indexId, symbolKey)},
 * and rename continuity is owned by the alias registry, not by the hash.
 */
public final class SymbolIds {
    public static final int ID_LENGTH = 36;

    /** Scope used by analyzers running outside a persisted index (unit tests). */
    public static final String UNSCOPED = "unscoped";

    private SymbolIds() {
    }

    public static String symbolId(String indexId, SymbolKey key) {
        if (key == null)
            throw new IllegalArgumentException("symbol key must not be null");
        return hashId(indexId, key.encode());
    }

    public static String edgeId(String indexId, EdgeKey key) {
        if (key == null)
            throw new IllegalArgumentException("edge key must not be null");
        return edgeId(indexId, key.encode());
    }

    public static String edgeId(String indexId, String edgeKey) {
        if (edgeKey == null || edgeKey.isEmpty())
            throw new IllegalArgumentException("edge key must not be empty");
        return hashId(indexId, edgeKey);
    }

    public static String hashId(String indexId, String naturalKey) {
        String scope = indexId == null || indexId.isBlank() ? UNSCOPED : indexId;
        String digest = DigestHelper.sha256Hex((scope + ":" + naturalKey)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return digest.substring(0, ID_LENGTH);
    }
}
