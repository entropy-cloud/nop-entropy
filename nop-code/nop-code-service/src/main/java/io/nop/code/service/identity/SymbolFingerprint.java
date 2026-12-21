package io.nop.code.service.identity;

import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.util.DigestHelper;

/**
 * Language-neutral body fingerprint of one symbol: the source text inside the symbol's
 * declaration range, whitespace-normalized and hashed.
 *
 * <p>It is a matching aid, never an identity: an edit changes the fingerprint, so it can
 * only decide whether two declarations are "the same body at a new name/location". The
 * range comes from the analyzer (line/column/endLine/endColumn), which every language
 * already fills.
 */
public final class SymbolFingerprint {
    private SymbolFingerprint() {
    }

    public static String of(String sourceCode, CodeSymbol symbol) {
        if (sourceCode == null || symbol == null || symbol.getLine() <= 0)
            return null;
        String[] lines = sourceCode.split("\n", -1);
        int startLine = Math.max(1, symbol.getLine());
        int endLine = symbol.getEndLine() >= startLine ? symbol.getEndLine() : startLine;
        if (startLine > lines.length)
            return null;
        StringBuilder body = new StringBuilder();
        for (int lineNo = startLine; lineNo <= endLine && lineNo <= lines.length; lineNo++) {
            String line = lines[lineNo - 1];
            int from = lineNo == startLine ? Math.max(0, symbol.getColumn() - 1) : 0;
            int to = lineNo == endLine && symbol.getEndColumn() > 0
                    ? Math.min(line.length(), symbol.getEndColumn())
                    : line.length();
            if (to > from)
                body.append(line, from, to);
            body.append('\n');
        }
        String normalized = body.toString().replaceAll("\\s+", " ").trim();
        if (normalized.isEmpty())
            return null;
        return DigestHelper.sha256Hex(normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
