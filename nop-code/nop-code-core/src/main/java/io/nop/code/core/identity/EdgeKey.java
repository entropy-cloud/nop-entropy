package io.nop.code.core.identity;

import java.util.Objects;

/**
 * Versioned natural key of one derived edge:
 * {@code v1|edgeKind|fromSymbolKey|toSymbolKey|occurrenceOrdinal}.
 *
 * <p>Fields are length-prefixed like {@link SymbolKey}. The key never embeds a
 * random symbol id, line or column: {@code fromSymbolKey}/{@code toSymbolKey} are the
 * natural keys of the endpoints (or a qualified-name reference when the target is not
 * resolved) and {@code occurrenceOrdinal} separates parallel edges in source order.
 */
public final class EdgeKey {
    public static final String VERSION = "v1";

    private final String edgeKind;
    private final String fromSymbolKey;
    private final String toSymbolKey;
    private final int occurrenceOrdinal;

    EdgeKey(String edgeKind, String fromSymbolKey, String toSymbolKey, int occurrenceOrdinal) {
        this.edgeKind = edgeKind;
        this.fromSymbolKey = fromSymbolKey;
        this.toSymbolKey = toSymbolKey;
        this.occurrenceOrdinal = occurrenceOrdinal;
    }

    public String getEdgeKind() {
        return edgeKind;
    }

    public String getFromSymbolKey() {
        return fromSymbolKey;
    }

    public String getToSymbolKey() {
        return toSymbolKey;
    }

    public int getOccurrenceOrdinal() {
        return occurrenceOrdinal;
    }

    public String encode() {
        StringBuilder sb = new StringBuilder(VERSION);
        appendField(sb, edgeKind);
        appendField(sb, fromSymbolKey);
        appendField(sb, toSymbolKey);
        appendField(sb, Integer.toString(occurrenceOrdinal));
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String value) {
        String text = value == null ? "" : value;
        sb.append('|').append(text.length()).append(':').append(text);
    }

    @Override
    public String toString() {
        return encode();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof EdgeKey))
            return false;
        EdgeKey other = (EdgeKey) o;
        return occurrenceOrdinal == other.occurrenceOrdinal
                && edgeKind.equals(other.edgeKind)
                && fromSymbolKey.equals(other.fromSymbolKey)
                && toSymbolKey.equals(other.toSymbolKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(edgeKind, fromSymbolKey, toSymbolKey, occurrenceOrdinal);
    }
}
