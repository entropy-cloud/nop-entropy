package io.nop.artifactpatch.core.json;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.Limits;

import java.nio.charset.CharacterCodingException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Canonical JSON (design §4.2): the manifest byte representation.
 *
 * Writer rules: UTF-8, no BOM, object keys sorted by UTF-8 byte order, compact
 * (no whitespace), no trailing newline, only object/array/string/integer/
 * boolean/null, integers are signed 64-bit, non-ASCII emitted raw (no backslash-u escapes),
 * control chars via shortest escape with lowercase backslash-u 4-hex (e.g. u0001).
 *
 * Reader rules: reject duplicate keys, floats/exponents, integers outside
 * signed 64-bit, nesting > 64, payloads > 32 MiB, trailing content, invalid
 * UTF-8; unknown fields are a schema-layer concern (only the manifest root may
 * carry {@code x-}).
 */
public final class CanonicalJson {
    private CanonicalJson() {
    }

    // ===== writer =====

    public static byte[] write(Object value) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, value);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void writeValue(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (v instanceof Integer || v instanceof Long) {
            sb.append(((Number) v).longValue());
        } else if (v instanceof String s) {
            writeString(sb, s);
        } else if (v instanceof Map<?, ?> m) {
            writeObject(sb, m);
        } else if (v instanceof List<?> l) {
            writeArray(sb, l);
        } else {
            throw new IllegalArgumentException(
                    "not canonical-JSON representable: " + v.getClass().getName());
        }
    }

    private static void writeObject(StringBuilder sb, Map<?, ?> m) {
        List<Map.Entry<?, ?>> entries = new ArrayList<>(m.entrySet());
        entries.sort((a, b) -> ContainerUtf8.compare(
                String.valueOf(a.getKey()), String.valueOf(b.getKey())));
        sb.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> e : entries) {
            if (!first)
                sb.append(',');
            first = false;
            writeString(sb, String.valueOf(e.getKey()));
            sb.append(':');
            writeValue(sb, e.getValue());
        }
        sb.append('}');
    }

    private static void writeArray(StringBuilder sb, List<?> l) {
        sb.append('[');
        boolean first = true;
        for (Object o : l) {
            if (!first)
                sb.append(',');
            first = false;
            writeValue(sb, o);
        }
        sb.append(']');
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isSurrogate(c)) {
                // accept a valid pair as-is (raw UTF-8), reject unpaired
                if (Character.isHighSurrogate(c) && i + 1 < s.length()
                        && Character.isLowSurrogate(s.charAt(i + 1))) {
                    sb.append(c).append(s.charAt(++i));
                    continue;
                }
                throw new IllegalArgumentException("unpaired surrogate in canonical string");
            }
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20)
                        sb.append(String.format("\\u%04x", (int) c));
                    else
                        sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    // ===== reader =====

    /** Parses canonical-constrained JSON bytes into Java values. */
    public static Object parse(byte[] bytes) {
        if (bytes.length > Limits.MAX_MANIFEST_BYTES)
            throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_MANIFEST, "JSON payload over budget")
                    .param("limit", Limits.MAX_MANIFEST_BYTES);
        String text = decodeUtf8(bytes);
        rejectUnpairedSurrogates(text);
        Parser p = new Parser(text);
        Object v = p.value(0);
        p.skipWs();
        if (!p.eof())
            throw p.err("trailing content after JSON value");
        return v;
    }

    /** Strings must be valid Unicode scalar sequences (design §4.2 rule 5). */
    private static void rejectUnpairedSurrogates(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (!(i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))))
                    throw new ArtifactPatchException(ArtifactPatchErrors.JSON_INVALID,
                            "unpaired high surrogate");
                i++;
            } else if (Character.isLowSurrogate(c)) {
                throw new ArtifactPatchException(ArtifactPatchErrors.JSON_INVALID, "unpaired low surrogate");
            }
        }
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ArtifactPatchException(ArtifactPatchErrors.JSON_INVALID, "invalid UTF-8");
        }
    }

    /** Internal string comparison by UTF-8 byte order (shared with scanner). */
    static final class ContainerUtf8 {
        static int compare(String a, String b) {
            byte[] ba = a.getBytes(StandardCharsets.UTF_8);
            byte[] bb = b.getBytes(StandardCharsets.UTF_8);
            int n = Math.min(ba.length, bb.length);
            for (int i = 0; i < n; i++) {
                int d = (ba[i] & 0xff) - (bb[i] & 0xff);
                if (d != 0)
                    return d;
            }
            return ba.length - bb.length;
        }
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        ArtifactPatchException err(String msg) {
            return new ArtifactPatchException(ArtifactPatchErrors.JSON_INVALID, msg)
                    .param("pos", pos);
        }

        boolean eof() {
            return pos >= s.length();
        }

        void skipWs() {
            while (pos < s.length() && isWs(s.charAt(pos)))
                pos++;
        }

        private static boolean isWs(char c) {
            return c == ' ' || c == '\t' || c == '\n' || c == '\r';
        }

        Object value(int depth) {
            if (depth > Limits.MAX_JSON_DEPTH)
                throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_DEPTH_JSON,
                        "JSON nesting over budget").param("limit", Limits.MAX_JSON_DEPTH);
            skipWs();
            if (eof())
                throw err("unexpected end of input");
            char c = s.charAt(pos);
            switch (c) {
                case '{':
                    return object(depth);
                case '[':
                    return array(depth);
                case '"':
                    return string();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9'))
                        return number();
                    throw err("unexpected character");
            }
        }

        private void expect(String word) {
            if (!s.startsWith(word, pos))
                throw err("invalid literal");
            pos += word.length();
        }

        private Map<String, Object> object(int depth) {
            pos++; // {
            Map<String, Object> out = new LinkedHashMap<>();
            skipWs();
            if (!eof() && s.charAt(pos) == '}') {
                pos++;
                return out;
            }
            while (true) {
                skipWs();
                if (eof() || s.charAt(pos) != '"')
                    throw err("object key expected");
                String key = string();
                skipWs();
                if (eof() || s.charAt(pos) != ':')
                    throw err("':' expected");
                pos++;
                if (out.containsKey(key))
                    throw new ArtifactPatchException(ArtifactPatchErrors.JSON_DUPLICATE_KEY,
                            "duplicate JSON key").param("key", key);
                out.put(key, value(depth + 1));
                skipWs();
                if (eof())
                    throw err("unterminated object");
                char c = s.charAt(pos++);
                if (c == '}')
                    return out;
                if (c != ',')
                    throw err("',' or '}' expected");
            }
        }

        private List<Object> array(int depth) {
            pos++; // [
            List<Object> out = new ArrayList<>();
            skipWs();
            if (!eof() && s.charAt(pos) == ']') {
                pos++;
                return out;
            }
            while (true) {
                out.add(value(depth + 1));
                skipWs();
                if (eof())
                    throw err("unterminated array");
                char c = s.charAt(pos++);
                if (c == ']')
                    return out;
                if (c != ',')
                    throw err("',' or ']' expected");
            }
        }

        private String string() {
            pos++; // opening quote
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (eof())
                    throw err("unterminated string");
                char c = s.charAt(pos++);
                if (c == '"')
                    return sb.toString();
                if (c == '\\') {
                    if (eof())
                        throw err("unterminated escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length())
                                throw err("bad \\u escape");
                            int cp = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            pos += 4;
                            sb.append((char) cp); // surrogate pairs recombine via String
                        }
                        default -> throw err("bad escape char");
                    }
                } else if (c < 0x20) {
                    throw err("raw control char in string");
                } else {
                    sb.append(c);
                }
            }
        }

        private Object number() {
            int start = pos;
            if (s.charAt(pos) == '-')
                pos++;
            while (!eof() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9')
                pos++;
            boolean isInt = true;
            if (!eof() && s.charAt(pos) == '.') {
                isInt = false;
                pos++;
                while (!eof() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9')
                    pos++;
            }
            if (!eof() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isInt = false;
                pos++;
                if (!eof() && (s.charAt(pos) == '+' || s.charAt(pos) == '-'))
                    pos++;
                while (!eof() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9')
                    pos++;
            }
            String tok = s.substring(start, pos);
            if (!isInt)
                throw new ArtifactPatchException(ArtifactPatchErrors.JSON_NUMBER,
                        "floats are not representable").param("token", tok);
            try {
                return Long.parseLong(tok);
            } catch (NumberFormatException e) {
                throw new ArtifactPatchException(ArtifactPatchErrors.JSON_NUMBER,
                        "integer outside signed 64-bit range").param("token", tok);
            }
        }
    }
}
