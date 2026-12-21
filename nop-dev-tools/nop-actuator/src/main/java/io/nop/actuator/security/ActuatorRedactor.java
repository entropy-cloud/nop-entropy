/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.security;

import io.nop.actuator.ActuatorConfigs;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, over-masking redactor (design §5.3). It matches normalized name segment windows
 * against a token set, applies value-shape rules to every string scalar, and applies both structurally to
 * JSON trees and XML nodes. There is no switch that unmasks.
 */
public class ActuatorRedactor {
    public static final String MASK = "***";

    public static final String MODE_STRUCTURED = "structured";
    public static final String MODE_BEST_EFFORT_TEXT = "best-effort-text";
    public static final String MODE_NONE = "none";

    public static final Set<String> SECRET_TOKENS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "password", "passwd", "pwd", "secret", "token", "credential",
            "apikey", "accesskey", "secretkey", "privatekey", "enckey",
            "encryptkey", "encryptionkey", "aeskey", "signkey", "masterkey", "hmackey", "jwtkey",
            "salt", "jwt", "cookie", "authorization", "sessionid", "connectionstring", "dsn",
            "keystore", "keypassword")));

    private static final Pattern PEM_BLOCK = Pattern.compile(
            "-----BEGIN [A-Z ]*-----[\\s\\S]*?(?:-----END [A-Z ]*-----|\\z)");

    private static final Pattern JWT = Pattern.compile(
            "^eyJ[A-Za-z0-9_-]*\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$");

    private static final Pattern V1_CIPHER = Pattern.compile("^v1:[A-Za-z0-9+/=_-]{16,}$");

    private static final Pattern URL_USER_INFO = Pattern.compile("([a-zA-Z][a-zA-Z0-9+.-]*://)([^/@\\s]+)@");

    static final Pattern INLINE_CREDENTIAL = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|access[_-]?key|api[_-]?key|credential|"
                    + "client[_-]?secret|encrypt[_-]?key|aes[_-]?key)(\\s*=\\s*)"
                    + "(\"[^\"]*\"|'[^']*'|[^;&\\s]+)");

    /**
     * Whether the value carries an inline {@code key=value} credential. Single source of truth for
     * value-shape classification, so mask reasons can never drift from the masking rules.
     */
    public static boolean matchesInlineCredential(String value) {
        return value != null && INLINE_CREDENTIAL.matcher(value).find();
    }

    /**
     * Normalizes a name into lowercase alphanumeric segments, inserting {@code -} at lower→upper,
     * letter→digit and digit→letter boundaries first.
     */
    public static List<String> normalizeName(String name) {
        List<String> segments = new ArrayList<>();
        if (name == null)
            return segments;

        StringBuilder normalized = new StringBuilder(name.length() + 8);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (i > 0) {
                char prev = name.charAt(i - 1);
                boolean boundary = (Character.isLowerCase(prev) && Character.isUpperCase(c))
                        || (Character.isLetter(prev) && Character.isDigit(c))
                        || (Character.isDigit(prev) && Character.isLetter(c));
                if (boundary)
                    normalized.append('-');
            }
            normalized.append(c);
        }

        for (String segment : normalized.toString().toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!segment.isEmpty())
                segments.add(segment);
        }
        return segments;
    }

    /**
     * Whether a field name denotes secret material. Any contiguous segment window is concatenated and matched
     * against the normalized token set; pure numeric segments are dropped first.
     */
    public boolean matchesSecretName(String name) {
        // Preserve the platform baseline (StringHelper.maskSecretVar) as a subset of this algorithm.
        if (StringHelper.isSecretVar(name))
            return true;

        List<String> segments = new ArrayList<>();
        for (String segment : normalizeName(name)) {
            if (!isNumeric(segment))
                segments.add(segment);
        }

        Set<String> tokens = currentTokens();
        for (int i = 0; i < segments.size(); i++) {
            StringBuilder window = new StringBuilder();
            for (int j = i; j < segments.size(); j++) {
                window.append(segments.get(j));
                if (tokens.contains(window.toString()))
                    return true;
            }
        }
        return false;
    }

    /**
     * Applies the value-shape rules to one string scalar: PEM private key, JWT, {@code @sec:} / {@code v1:}
     * cipher, URL userinfo and embedded connection-string credentials.
     */
    public String redactValue(String value) {
        if (value == null || value.isEmpty())
            return value;

        String result = PEM_BLOCK.matcher(value).replaceAll(MASK);

        String trimmed = result.trim();
        if (JWT.matcher(trimmed).matches())
            return MASK;
        if (trimmed.startsWith("@sec:"))
            return MASK;
        if (V1_CIPHER.matcher(trimmed).matches())
            return MASK;

        result = URL_USER_INFO.matcher(result).replaceAll("$1" + MASK + "@");
        result = INLINE_CREDENTIAL.matcher(result).replaceAll("$1$2" + MASK);
        return result;
    }

    /**
     * Recursively redacts a JSON/YAML tree. A secret key replaces its whole value; string scalars still run
     * the value-shape rules.
     */
    public RedactionResult<Object> redactJson(Object value) {
        Counter counter = new Counter();
        Object redacted = redactJsonNode(value, counter);
        return new RedactionResult<>(redacted, counter.count, MODE_STRUCTURED);
    }

    /**
     * Redacts an XML document while keeping its structure. Parsing failures degrade explicitly to the
     * best-effort text rules.
     */
    public RedactionResult<String> redactXml(String xml) {
        if (xml == null)
            return new RedactionResult<>(null, 0, MODE_NONE);

        XNode node;
        try {
            node = XNode.parse(xml);
        } catch (Exception e) {
            return redactText(xml);
        }

        Counter counter = new Counter();
        redactXmlNode(node, null, counter);
        return new RedactionResult<>(node.xml(), counter.count, MODE_STRUCTURED);
    }

    /**
     * Best-effort redaction of unstructured text: the value-shape rules plus plan 2650
     * line rules — {@code key: value} / {@code KEY=value} lines whose key names secret
     * material, and standalone indented value lines under a secret key (YAML block
     * scalars, {@code .env} assignments). Over-masking by design.
     */
    public RedactionResult<String> redactText(String text) {
        if (text == null)
            return new RedactionResult<>(null, 0, MODE_NONE);
        String redacted = redactValue(text);
        redacted = redactSecretLines(redacted);
        return new RedactionResult<>(redacted, Objects.equals(redacted, text) ? 0 : 1, MODE_BEST_EFFORT_TEXT);
    }

    /**
     * plan 2650 (findings nop-actuator F-01): the inline {@code key=value} shape misses
     * YAML/properties colon forms ({@code accessKey: AKIA...}), {@code .env} assignments
     * whose key has separators ({@code DB_PASSWORD=...}) and standalone value lines under
     * a secret key ({@code password:\n    hunter2}). Mask those deterministically.
     */
    private String redactSecretLines(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        int count = 0;
        boolean changed = false;
        int blockIndent = -1; // when >= 0: masking an indented block under a secret key line
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (blockIndent >= 0) {
                int indent = leadingSpaces(line);
                if (!line.trim().isEmpty() && indent > blockIndent) {
                    sb.append(replaceNonComment(line)).append(i == lines.length - 1 ? "" : "\n");
                    changed = true;
                    continue;
                }
                blockIndent = -1;
            }
            Matcher m = SECRET_KEY_LINE.matcher(line);
            if (m.matches() && matchesSecretName(m.group(2))) {
                String value = m.group(4);
                if (value == null || value.isEmpty()) {
                    // YAML block: the value is the following, more-indented lines
                    blockIndent = leadingSpaces(line);
                    sb.append(line).append(i == lines.length - 1 ? "" : "\n");
                } else {
                    // keep trailing comments intact
                    int comment = value.indexOf(" #");
                    String tail = comment >= 0 ? value.substring(comment) : "";
                    String head = comment >= 0 ? value.substring(0, comment) : value;
                    sb.append(line, 0, m.start(4)).append(MASK).append(tail)
                            .append(i == lines.length - 1 ? "" : "\n");
                    count++;
                }
                changed = true;
                continue;
            }
            sb.append(line).append(i == lines.length - 1 ? "" : "\n");
        }
        return changed ? sb.toString() : text;
    }

    private static final java.util.regex.Pattern SECRET_KEY_LINE = java.util.regex.Pattern.compile(
            "^([ \\t]*(?:-[ \\t]+)?)([A-Za-z][A-Za-z0-9_.-]*)(\\s*:\\s*|\\s*=\\s*|:\\s*)(.*?)(\\s*)$");

    private static int leadingSpaces(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t'))
            i++;
        return i;
    }

    private static String replaceNonComment(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("#"))
            return line;
        int comment = line.indexOf(" #");
        if (comment >= 0)
            return line.substring(0, comment) + MASK + line.substring(comment);
        return line.substring(0, leadingSpaces(line)) + MASK;
    }

    private Object redactJsonNode(Object value, Counter counter) {
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            Map<Object, Object> ret = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (matchesSecretName(key)) {
                    ret.put(entry.getKey(), MASK);
                    counter.count++;
                } else {
                    ret.put(entry.getKey(), redactJsonNode(entry.getValue(), counter));
                }
            }
            return ret;
        }

        if (value instanceof List) {
            List<Object> ret = new ArrayList<>();
            for (Object item : (List<?>) value) {
                ret.add(redactJsonNode(item, counter));
            }
            return ret;
        }

        if (value instanceof String) {
            String text = (String) value;
            String redacted = redactValue(text);
            if (!Objects.equals(redacted, text))
                counter.count++;
            return redacted;
        }

        return value;
    }

    private void redactXmlNode(XNode node, String nameContext, Counter counter) {
        String tag = node.getTagName();
        String context = nameContext;

        if ("property".equals(tag)) {
            String name = node.attrText("name");
            if (name != null)
                context = name;
        }

        boolean constructorArg = "constructor-arg".equals(tag);
        boolean secretContext = context != null && matchesSecretName(context);

        for (String attr : new ArrayList<>(node.getAttrNames())) {
            String value = node.attrText(attr);
            if (value == null)
                continue;

            if ("constructor-arg".equals(tag) && ("ref".equals(attr) || "index".equals(attr)))
                continue;
            if ("property".equals(tag) && "name".equals(attr))
                continue;
            if ("bean".equals(tag) && ("id".equals(attr) || "name".equals(attr)))
                continue;

            if (constructorArg && "value".equals(attr)) {
                node.setAttr(attr, MASK);
                counter.count++;
                continue;
            }

            if (secretContext) {
                node.setAttr(attr, MASK);
                counter.count++;
                continue;
            }

            String attrContext = "property".equals(tag) && "value".equals(attr) ? context : tag + attr;
            if (attrContext != null && matchesSecretName(attrContext)) {
                node.setAttr(attr, MASK);
                counter.count++;
                continue;
            }

            String redacted = redactValue(value);
            if (!Objects.equals(redacted, value)) {
                node.setAttr(attr, redacted);
                counter.count++;
            }
        }

        String text = node.contentText();
        if (text != null && !text.trim().isEmpty()) {
            if (constructorArg || ("value".equals(tag) && context == null) || secretContext) {
                node.content(MASK);
                counter.count++;
            } else {
                String redacted = redactValue(text);
                if (!Objects.equals(redacted, text)) {
                    node.content(redacted);
                    counter.count++;
                }
            }
        }

        for (XNode child : node.getChildren()) {
            redactXmlNode(child, context, counter);
        }
    }

    private Set<String> currentTokens() {
        Set<String> tokens = new HashSet<>(SECRET_TOKENS);

        String extra = ActuatorConfigs.CFG_ACTUATOR_REDACT_EXTRA_NAME_TOKENS.get();
        if (extra != null) {
            for (String part : extra.split(",")) {
                String token = part.trim();
                if (token.isEmpty())
                    continue;
                tokens.add(token.toLowerCase(Locale.ROOT));

                StringBuilder joined = new StringBuilder();
                for (String segment : normalizeName(token)) {
                    joined.append(segment);
                }
                if (joined.length() > 0)
                    tokens.add(joined.toString());
            }
        }
        return tokens;
    }

    private boolean isNumeric(String segment) {
        for (int i = 0; i < segment.length(); i++) {
            if (!Character.isDigit(segment.charAt(i)))
                return false;
        }
        return !segment.isEmpty();
    }

    private static final class Counter {
        int count;
    }

    /**
     * Redacted value plus the number of masked fields and the redaction mode that was applied.
     */
    public static final class RedactionResult<T> {
        private final T value;
        private final int redactedCount;
        private final String mode;

        RedactionResult(T value, int redactedCount, String mode) {
            this.value = value;
            this.redactedCount = redactedCount;
            this.mode = mode;
        }

        public T getValue() {
            return value;
        }

        public int getRedactedCount() {
            return redactedCount;
        }

        public String getMode() {
            return mode;
        }
    }
}
