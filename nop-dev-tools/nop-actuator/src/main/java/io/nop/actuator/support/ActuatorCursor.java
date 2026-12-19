/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.support;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_CURSOR;

/**
 * Stable opaque cursor (design §5.4): {@code base64url(JSON{v:1, endpoint, scope, after})}. It carries the
 * stable sort key of the last returned item, never an offset, and is bound to one endpoint and one normalized
 * request scope.
 */
public final class ActuatorCursor {
    private static final int VERSION = 1;

    private static final int SCOPE_DIGEST_LENGTH = 16;

    private ActuatorCursor() {
    }

    public static String encode(String endpointId, String scope, String after) {
        if (endpointId == null || scope == null || after == null || after.isEmpty())
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("v", VERSION);
        data.put("endpoint", endpointId);
        data.put("scope", scope);
        data.put("after", after);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(JsonTool.serialize(data, false).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Decodes a cursor for the given endpoint and scope, rejecting any mismatch or malformed input.
     *
     * @return the stable sort key to continue after
     */
    public static String decode(String cursor, String endpointId, String scope) {
        if (cursor == null || cursor.isEmpty())
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);

        Object parsed;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(cursor);
            parsed = JsonTool.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR, e);
        }

        if (!(parsed instanceof Map))
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);
        Map<?, ?> data = (Map<?, ?>) parsed;

        Object version = data.get("v");
        if (!(version instanceof Number) || ((Number) version).intValue() != VERSION)
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);
        if (!endpointId.equals(data.get("endpoint")))
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);
        if (!scope.equals(data.get("scope")))
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);

        Object after = data.get("after");
        if (!(after instanceof String) || ((String) after).isEmpty())
            throw new NopException(ERR_ACTUATOR_INVALID_CURSOR);
        return (String) after;
    }

    /**
     * Deterministic short digest of normalized request parameters: parameter names are sorted, null values are
     * skipped, and the caller's insertion order does not matter.
     */
    public static String scope(Map<String, ?> params) {
        StringBuilder text = new StringBuilder();
        if (params != null) {
            for (Map.Entry<String, ?> entry : new TreeMap<String, Object>(params).entrySet()) {
                if (entry.getValue() == null)
                    continue;
                if (text.length() > 0)
                    text.append('&');
                text.append(entry.getKey()).append('=').append(entry.getValue());
            }
        }
        return sha256Hex(text.toString()).substring(0, SCOPE_DIGEST_LENGTH);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
