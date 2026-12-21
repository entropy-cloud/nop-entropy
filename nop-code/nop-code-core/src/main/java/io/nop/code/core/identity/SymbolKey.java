package io.nop.code.core.identity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Versioned natural key of one code symbol.
 *
 * <p>The key is {@code v1|language|kind|declaringTypeFqn|memberName|erasedParamTypes|occurrenceOrdinal},
 * with every field length-prefixed so that a field containing {@code |}, {@code :} or any other
 * separator can never be confused with a field boundary. It contains no line, column, absolute
 * path or timestamp: moving a declaration inside its file keeps the key.
 *
 * <p>{@code occurrenceOrdinal} is the only position-dependent part and is reserved for
 * constructs without a stable name (anonymous/local types, lambdas, same-erasure overloads).
 */
public final class SymbolKey {
    public static final String VERSION = "v1";

    private final String language;
    private final String kind;
    private final String declaringTypeFqn;
    private final String memberName;
    private final List<String> erasedParamTypes;
    private final int occurrenceOrdinal;

    SymbolKey(String language, String kind, String declaringTypeFqn, String memberName,
              List<String> erasedParamTypes, int occurrenceOrdinal) {
        this.language = language;
        this.kind = kind;
        this.declaringTypeFqn = declaringTypeFqn;
        this.memberName = memberName;
        this.erasedParamTypes = erasedParamTypes.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(erasedParamTypes));
        this.occurrenceOrdinal = occurrenceOrdinal;
    }

    public String getLanguage() {
        return language;
    }

    public String getKind() {
        return kind;
    }

    public String getDeclaringTypeFqn() {
        return declaringTypeFqn;
    }

    public String getMemberName() {
        return memberName;
    }

    public List<String> getErasedParamTypes() {
        return erasedParamTypes;
    }

    public int getOccurrenceOrdinal() {
        return occurrenceOrdinal;
    }

    /** Canonical, unambiguous string form; the only input of the initial symbol id. */
    public String encode() {
        StringBuilder sb = new StringBuilder(VERSION);
        appendField(sb, language);
        appendField(sb, kind);
        appendField(sb, declaringTypeFqn);
        appendField(sb, memberName);
        appendField(sb, encodeParams());
        appendField(sb, Integer.toString(occurrenceOrdinal));
        return sb.toString();
    }

    /** Inverse of {@link #encode()}; used by the registry to bump the occurrence ordinal. */
    public static SymbolKey parse(String encoded) {
        if (encoded == null || !encoded.startsWith(VERSION + "|"))
            throw new IllegalArgumentException("not a " + VERSION + " symbol key: " + encoded);
        List<String> fields = new ArrayList<>();
        int pos = VERSION.length();
        while (pos < encoded.length()) {
            if (encoded.charAt(pos) != '|')
                throw new IllegalArgumentException("malformed symbol key at " + pos + ": " + encoded);
            int colon = encoded.indexOf(':', pos + 1);
            if (colon < 0)
                throw new IllegalArgumentException("malformed symbol key at " + pos + ": " + encoded);
            int len;
            try {
                len = Integer.parseInt(encoded.substring(pos + 1, colon));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("malformed field length: " + encoded, e);
            }
            int start = colon + 1;
            if (start + len > encoded.length())
                throw new IllegalArgumentException("truncated symbol key field: " + encoded);
            fields.add(encoded.substring(start, start + len));
            pos = start + len;
        }
        if (fields.size() != 6)
            throw new IllegalArgumentException("expected 6 fields, got " + fields.size() + ": " + encoded);
        return new SymbolKey(fields.get(0), fields.get(1), fields.get(2), fields.get(3),
                decodeParams(fields.get(4)), parseIntField(fields.get(5)));
    }

    /** Copy with another occurrence ordinal (registry disambiguation for expired tombstones). */
    public SymbolKey withOccurrenceOrdinal(int ordinal) {
        return new SymbolKey(language, kind, declaringTypeFqn, memberName, erasedParamTypes, ordinal);
    }

    private static List<String> decodeParams(String encoded) {
        List<String> params = new ArrayList<>();
        if (encoded == null || encoded.isEmpty()) return params;
        int comma = encoded.indexOf(',');
        String countText = comma < 0 ? encoded : encoded.substring(0, comma);
        int count;
        try {
            count = Integer.parseInt(countText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("malformed param list: " + encoded, e);
        }
        int pos = comma < 0 ? encoded.length() : comma;
        for (int i = 0; i < count; i++) {
            if (pos >= encoded.length() || encoded.charAt(pos) != ',')
                throw new IllegalArgumentException("malformed param list: " + encoded);
            int colon = encoded.indexOf(':', pos + 1);
            if (colon < 0) throw new IllegalArgumentException("malformed param list: " + encoded);
            int len = Integer.parseInt(encoded.substring(pos + 1, colon));
            int start = colon + 1;
            if (start + len > encoded.length())
                throw new IllegalArgumentException("truncated param: " + encoded);
            params.add(encoded.substring(start, start + len));
            pos = start + len;
        }
        if (pos != encoded.length())
            throw new IllegalArgumentException("trailing param data: " + encoded);
        return params;
    }

    private static int parseIntField(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("malformed occurrence ordinal: " + value, e);
        }
    }

    private String encodeParams() {
        StringBuilder sb = new StringBuilder();
        sb.append(erasedParamTypes.size());
        for (String param : erasedParamTypes) {
            sb.append(',').append(length(param)).append(':').append(param);
        }
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String value) {
        String text = value == null ? "" : value;
        sb.append('|').append(length(text)).append(':').append(text);
    }

    private static int length(String text) {
        return text.length();
    }

    @Override
    public String toString() {
        return encode();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof SymbolKey))
            return false;
        SymbolKey other = (SymbolKey) o;
        return occurrenceOrdinal == other.occurrenceOrdinal
                && language.equals(other.language)
                && kind.equals(other.kind)
                && declaringTypeFqn.equals(other.declaringTypeFqn)
                && memberName.equals(other.memberName)
                && erasedParamTypes.equals(other.erasedParamTypes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(language, kind, declaringTypeFqn, memberName, erasedParamTypes, occurrenceOrdinal);
    }
}
