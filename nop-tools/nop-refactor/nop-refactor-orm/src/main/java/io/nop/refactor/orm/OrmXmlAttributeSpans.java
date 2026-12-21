package io.nop.refactor.orm;

import io.nop.lint.core.node.LintNode;
import io.nop.lint.core.node.LintTree;
import io.nop.lint.core.node.SourceRange;
import io.nop.lint.core.xml.XmlSourceParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The quote-aware attribute-value sub-locator over element start-tag raw
 * text (plan 2658 baseline: the XmlSourceParser facade reports each
 * element's range as its whole start-tag span — the adapter locates the
 * value sub-span of one attribute inside that raw text with the same
 * quote-aware scan shape the parser itself uses, so attribute values
 * containing {@code >} stay safe).
 *
 * <p>All offsets are UTF-8 byte offsets in the enclosing file, consistent
 * with the {@link SourceRange} contract.</p>
 */
final class OrmXmlAttributeSpans {

    private OrmXmlAttributeSpans() {
    }

    /**
     * The byte span of {@code attrName}'s value inside one element's
     * start-tag, or null when the attribute is absent.
     */
    static SourceRange attributeValueSpan(LintNode element, String attrName) {
        return attributeValueSpan(element.text(), element.range().startByte(), attrName);
    }

    /**
     * The byte span of {@code attrName}'s value inside a start-tag raw text
     * that begins at {@code startByte} in the enclosing file.
     */
    static SourceRange attributeValueSpan(String startTagText, int startByte,
                                          String attrName) {
        int i = 1; // past '<'
        while (i < startTagText.length() && !Character.isWhitespace(startTagText.charAt(i))
                && startTagText.charAt(i) != '>' && startTagText.charAt(i) != '/') {
            i++;
        }
        int len = startTagText.length();
        while (i < len) {
            char c = startTagText.charAt(i);
            if (c == '/' || c == '>') {
                return null;
            }
            if (!Character.isWhitespace(c)) {
                int nameStart = i;
                while (i < len && !Character.isWhitespace(startTagText.charAt(i))
                        && startTagText.charAt(i) != '=' && startTagText.charAt(i) != '/'
                        && startTagText.charAt(i) != '>') {
                    i++;
                }
                String name = startTagText.substring(nameStart, i);
                while (i < len && Character.isWhitespace(startTagText.charAt(i))) {
                    i++;
                }
                if (i >= len || startTagText.charAt(i) != '=') {
                    continue;
                }
                i++;
                while (i < len && Character.isWhitespace(startTagText.charAt(i))) {
                    i++;
                }
                if (i >= len) {
                    return null;
                }
                char quote = startTagText.charAt(i);
                if (quote != '"' && quote != '\'') {
                    continue;
                }
                i++;
                int valueStart = i;
                while (i < len && startTagText.charAt(i) != quote) {
                    i++;
                }
                if (i >= len) {
                    return null;
                }
                int valueEnd = i;
                i++; // past the closing quote
                if (name.equals(attrName)) {
                    int valueStartByte = startByte + utf8Length(
                            startTagText.substring(0, valueStart));
                    int valueEndByte = valueStartByte + utf8Length(
                            startTagText.substring(valueStart, valueEnd));
                    return new SourceRange(valueStartByte, valueEndByte);
                }
            } else {
                i++;
            }
        }
        return null;
    }

    /**
     * The quoted attribute values of name {@code attrName} whose value is
     * exactly {@code expected}, across a whole file content (the view token
     * face: {@code <col id="prop"/>} and {@code <cell id="prop"/>} forms).
     * Preceded-by-name-char positions never match ({@code width} does not
     * bind {@code id}).
     */
    static List<SourceRange> attributeValueOccurrences(String content, int contentStartByte,
                                                       String attrName, String expected) {
        List<SourceRange> hits = new ArrayList<>();
        int len = content.length();
        int i = 0;
        while (i < len) {
            if (isNameChar(content.charAt(i))
                    && (i == 0 || !isNameChar(content.charAt(i - 1)))
                    && content.regionMatches(i, attrName, 0, attrName.length())) {
                int j = i + attrName.length();
                while (j < len && Character.isWhitespace(content.charAt(j))) {
                    j++;
                }
                if (j < len && content.charAt(j) == '=') {
                    j++;
                    while (j < len && Character.isWhitespace(content.charAt(j))) {
                        j++;
                    }
                    if (j < len && (content.charAt(j) == '"' || content.charAt(j) == '\'')) {
                        char quote = content.charAt(j);
                        int valueStart = ++j;
                        while (j < len && content.charAt(j) != quote) {
                            j++;
                        }
                        if (j < len && content.substring(valueStart, j).equals(expected)) {
                            int startByte = contentStartByte
                                    + utf8Length(content.substring(0, valueStart));
                            hits.add(new SourceRange(startByte,
                                    startByte + utf8Length(expected)));
                        }
                        i = j + 1;
                        continue;
                    }
                }
            }
            i++;
        }
        return hits;
    }

    /**
     * The text-token occurrences of {@code prop} in its {@code prop[...]}
     * form (the view.xml {@code <fields>} face), with an identifier boundary
     * before the name and a literal {@code '['} after it.
     */
    static List<SourceRange> textTokenOccurrences(String content, int contentStartByte,
                                                  String prop) {
        List<SourceRange> hits = new ArrayList<>();
        int len = content.length();
        int i = 0;
        while (i < len) {
            if ((i == 0 || !isIdentifierChar(content.charAt(i - 1)))
                    && content.regionMatches(i, prop, 0, prop.length())) {
                int after = i + prop.length();
                if (after < len && content.charAt(after) == '[') {
                    int startByte = contentStartByte + utf8Length(content.substring(0, i));
                    hits.add(new SourceRange(startByte, startByte + utf8Length(prop)));
                    i = after;
                    continue;
                }
            }
            i++;
        }
        return hits;
    }

    /**
     * Applies byte-accurate spans to the content: the bytes of each span are
     * replaced by the replacement text (the symbolIntact post-rename face).
     * Overlapping spans fail closed.
     */
    static String applySpans(String content, List<SourceRange> spans, String replacement) {
        List<SourceRange> sorted = new ArrayList<>(spans);
        sorted.sort((a, b) -> Integer.compare(a.startByte(), b.startByte()));
        for (int k = 1; k < sorted.size(); k++) {
            if (sorted.get(k).startByte() < sorted.get(k - 1).endByte()) {
                throw new io.nop.refactor.core.NopRefactorException(
                        "rewrite spans overlap (" + sorted.get(k - 1) + " / "
                                + sorted.get(k) + ") — a rename never produces an "
                                + "ambiguous edit list (fail-closed)");
            }
        }
        StringBuilder sb = new StringBuilder();
        int charPos = 0;
        int bytePos = 0;
        int spanIndex = 0;
        while (charPos <= content.length()) {
            if (spanIndex < sorted.size() && bytePos == sorted.get(spanIndex).startByte()) {
                SourceRange span = sorted.get(spanIndex);
                int spanChars = charLengthForBytes(content, charPos, span.length());
                charPos += spanChars;
                bytePos += span.length();
                sb.append(replacement);
                spanIndex++;
                continue;
            }
            if (charPos >= content.length()) {
                break;
            }
            char c = content.charAt(charPos);
            sb.append(c);
            charPos++;
            bytePos += utf8Length(String.valueOf(c));
        }
        if (bytePos != content.getBytes(StandardCharsets.UTF_8).length) {
            throw new io.nop.refactor.core.NopRefactorException(
                    "span arithmetic drifted off the content byte length — source and "
                            + "ranges are inconsistent (fail-closed)");
        }
        return sb.toString();
    }

    private static int charLengthForBytes(String content, int fromChar, int byteLength) {
        int bytes = 0;
        int chars = 0;
        while (fromChar + chars < content.length() && bytes < byteLength) {
            bytes += utf8Length(String.valueOf(content.charAt(fromChar + chars)));
            chars++;
        }
        return chars;
    }

    static int utf8Length(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == ':';
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /**
     * Parses content and returns the tree root (the reparse face of the
     * symbol-intact assertion); parse failures propagate — a rewritten file
     * that no longer parses is a loud failure, never a silent pass.
     */
    static LintTree reparse(String content) {
        return XmlSourceParser.parse(content);
    }
}
