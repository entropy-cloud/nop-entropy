/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.exceptions.ErrorCode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the 12 actuator error codes: exact code strings, non-empty English templates, declared placeholders and
 * per-code argument declarations. Complements the repo-wide duplicate check, which proves uniqueness but not
 * completeness.
 */
public class TestActuatorErrors {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

    @Test
    public void testCodesAreCompleteUniqueAndWellFormed() throws Exception {
        Set<String> expectedNames = Set.of("no-auth", "no-auth-checker", "permission-denied", "rate-limited",
                "invalid-path", "internal-path-not-allowed", "invalid-cursor", "invalid-argument",
                "feature-disabled", "not-supported", "response-too-large", "read-failed");

        TreeMap<String, ErrorCode> byCode = new TreeMap<>();
        for (Field field : NopActuatorErrors.class.getFields()) {
            if (field.getType() != ErrorCode.class)
                continue;
            ErrorCode code = (ErrorCode) field.get(null);
            assertEquals(null, byCode.put(code.getErrorCode(), code),
                    "duplicate error code: " + code.getErrorCode());
        }

        Set<String> actualNames = new HashSet<>();
        for (String code : byCode.keySet()) {
            assertTrue(code.startsWith("nop.err.actuator."), "unexpected error code prefix: " + code);
            actualNames.add(code.substring("nop.err.actuator.".length()));
        }
        assertEquals(expectedNames, actualNames);
        assertEquals(12, byCode.size());

        for (ErrorCode code : byCode.values()) {
            String message = code.getDescription();
            assertNotNull(message, "message template required: " + code.getErrorCode());
            assertFalse(message.trim().isEmpty(), "message template must not be blank: " + code.getErrorCode());
            assertFalse(containsHan(message), "message template must be English: " + message);

            Set<String> declared = new HashSet<>(Arrays.asList(code.getArgNames()));
            Matcher matcher = PLACEHOLDER.matcher(message);
            while (matcher.find()) {
                assertTrue(declared.contains(matcher.group(1)), "undeclared placeholder {" + matcher.group(1)
                        + "} in " + code.getErrorCode());
            }
        }

        assertTrue(argNames("invalid-path").contains(NopActuatorErrors.ARG_PATH));
        assertTrue(argNames("internal-path-not-allowed").contains(NopActuatorErrors.ARG_PATH));
        assertTrue(argNames("read-failed").contains(NopActuatorErrors.ARG_PATH));
        assertTrue(argNames("invalid-argument").contains(NopActuatorErrors.ARG_DETAIL));
    }

    private Set<String> argNames(String codeSuffix) throws Exception {
        Field field = NopActuatorErrors.class.getField("ERR_ACTUATOR_"
                + codeSuffix.toUpperCase().replace('-', '_'));
        ErrorCode code = (ErrorCode) field.get(null);
        return new HashSet<>(Arrays.asList(code.getArgNames()));
    }

    private boolean containsHan(String text) {
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }
}
