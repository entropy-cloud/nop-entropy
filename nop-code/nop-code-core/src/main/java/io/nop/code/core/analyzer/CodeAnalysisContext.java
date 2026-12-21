package io.nop.code.core.analyzer;

/**
 * Input of one file analysis.
 *
 * <p>{@code indexId} is the logical project scope that symbol ids are hashed with. It is
 * {@code null} only when an analyzer runs outside a persisted index (unit tests, ad-hoc tooling);
 * {@link io.nop.code.core.identity.SymbolIds} then uses its documented unscoped fallback. The
 * service always passes the real index id so a full rebuild and an incremental update agree.
 */
public final class CodeAnalysisContext {
    private final String indexId;
    private final String filePath;
    private final String sourceCode;

    public CodeAnalysisContext(String indexId, String filePath, String sourceCode) {
        this.indexId = indexId;
        this.filePath = filePath;
        this.sourceCode = sourceCode;
    }

    public static CodeAnalysisContext of(String filePath, String sourceCode) {
        return new CodeAnalysisContext(null, filePath, sourceCode);
    }

    public String getIndexId() {
        return indexId;
    }

    public String getFilePath() {
        return filePath;
    }

    public String getSourceCode() {
        return sourceCode;
    }
}
