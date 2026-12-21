package io.nop.code.core.identity;

/** Builder for {@link EdgeKey}; keeps field order and escaping identical everywhere. */
public final class EdgeKeyBuilder {
    private String edgeKind;
    private String fromSymbolKey = "";
    private String toSymbolKey = "";
    private int occurrenceOrdinal;

    private EdgeKeyBuilder() {
    }

    public static EdgeKeyBuilder create() {
        return new EdgeKeyBuilder();
    }

    public EdgeKeyBuilder edgeKind(String value) {
        this.edgeKind = value;
        return this;
    }

    public EdgeKeyBuilder from(String symbolKey) {
        this.fromSymbolKey = symbolKey == null ? "" : symbolKey;
        return this;
    }

    public EdgeKeyBuilder to(String symbolKey) {
        this.toSymbolKey = symbolKey == null ? "" : symbolKey;
        return this;
    }

    public EdgeKeyBuilder occurrenceOrdinal(int value) {
        this.occurrenceOrdinal = value;
        return this;
    }

    public EdgeKey build() {
        if (edgeKind == null || edgeKind.isEmpty())
            throw new IllegalStateException("edge key requires an edge kind");
        return new EdgeKey(edgeKind, fromSymbolKey, toSymbolKey, occurrenceOrdinal);
    }
}
