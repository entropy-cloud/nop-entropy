package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The {@code indexId} contract of {@code nop-code-cli-design.md} §3.6: it is both the ORM primary key
 * ({@code VARCHAR(36)}) and the first path segment of the artifact directory, so it must be a single
 * separator-free path segment.
 */
final class IndexIdSupport {
    static final int MAX_LENGTH = 36;

    static final Pattern PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,35}$");

    /** Windows reserved device names are rejected case-insensitively (design §3.6). */
    static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    static final String DERIVED_PREFIX = "code-";

    private static final int DERIVED_HASH_CHARS = 16;

    private IndexIdSupport() {
    }

    static boolean isValid(String indexId) {
        if (indexId == null || indexId.length() > MAX_LENGTH || !PATTERN.matcher(indexId).matches()) {
            return false;
        }
        return !WINDOWS_RESERVED_NAMES.contains(indexId.toUpperCase(Locale.ROOT));
    }

    /**
     * Default id: {@code code-} plus the first 16 hex chars of the SHA-256 of the canonical absolute
     * path's UTF-8 bytes. The path is written with {@code /} separators and no trailing separator
     * (design §3.6), so every spelling of the same directory derives the same id.
     */
    static String derive(Path projectRealPath) {
        String canonical = canonicalPath(projectRealPath);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return DERIVED_PREFIX + HexFormat.of().formatHex(digest).substring(0, DERIVED_HASH_CHARS);
        } catch (NoSuchAlgorithmException e) {
            throw NopException.adapt(e);
        }
    }

    static String canonicalPath(Path path) {
        String text = path.toString().replace('\\', '/');
        while (text.length() > 1 && text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }
}
