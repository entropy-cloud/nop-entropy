/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.security.ActuatorRedactor;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_REDACT_EXTRA_NAME_TOKENS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Redaction matrix from design §12.1: name matching (positive, real-name anchors, counterexamples), value
 * shapes, nested JSON/XML application, constructor-arg defaults, secret-subtree masking, fixed mask placeholder
 * and the maskSecretVar baseline.
 */
public class TestActuatorRedactor {
    private final ActuatorRedactor redactor = new ActuatorRedactor();

    @AfterEach
    public void clearConfig() {
        io.nop.core.unittest.BaseTestCase.clearTestConfig(CFG_ACTUATOR_REDACT_EXTRA_NAME_TOKENS.getName());
    }

    @Test
    public void testSecretNamesMasked() {
        List<String> names = Arrays.asList("password", "secret", "token", "access-key", "enc-key",
                "client_secret", "apiKey", "nop.datasource.password");
        for (String name : names) {
            assertTrue(redactor.matchesSecretName(name), "must mask name: " + name);
        }
    }

    @Test
    public void testRealNameAnchorsMasked() {
        assertTrue(redactor.matchesSecretName("nop.integration.feishu.encryptKey"));
        assertTrue(redactor.matchesSecretName("nop.config.encrypt-key"));
        assertTrue(redactor.matchesSecretName("encoding-aes-key"));
        assertTrue(redactor.matchesSecretName("api-key-1"));
        assertTrue(redactor.matchesSecretName("password2"));
        assertTrue(redactor.matchesSecretName("aes256Key"));
    }

    @Test
    public void testNonSecretNamesNotMasked() {
        for (String name : Arrays.asList("keyboard", "monkey", "tokenizer", "cache.key", "sort.key",
                "name", "url", "timeout")) {
            assertFalse(redactor.matchesSecretName(name), "must not mask name: " + name);
        }
    }

    @Test
    public void testMaskSecretVarBaselinePreserved() {
        for (String name : Arrays.asList("dbsecret", "user.password", "my-secret", "password")) {
            if (StringHelper.isSecretVar(name)) {
                assertTrue(redactor.matchesSecretName(name), "maskSecretVar baseline lost for: " + name);
            }
        }
    }

    @Test
    public void testValueShapeRules() {
        String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEow\n-----END RSA PRIVATE KEY-----";
        assertEquals(ActuatorRedactor.MASK, redactor.redactValue(pem));

        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl";
        assertEquals(ActuatorRedactor.MASK, redactor.redactValue(jwt));

        assertEquals(ActuatorRedactor.MASK, redactor.redactValue("@sec:v1:abcdef"));
        assertEquals(ActuatorRedactor.MASK, redactor.redactValue("v1:abcdefghijklmnopqrst"));

        String url = redactor.redactValue("jdbc:mysql://user:pass@host/db");
        assertTrue(url.contains(ActuatorRedactor.MASK + "@host"), "userinfo must be masked, host kept: " + url);
        assertFalse(url.contains("user:pass"));

        String text = redactor.redactValue("jdbc:mysql://host/db?password=abc123&useSSL=false");
        assertTrue(text.contains("password=" + ActuatorRedactor.MASK), "value must be masked, key kept: " + text);
        assertTrue(text.contains("useSSL=false"), "other params must be preserved: " + text);
        assertFalse(text.contains("abc123"));

        String accessKey = redactor.redactValue("accessKey=AKIA123&region=cn");
        assertTrue(accessKey.contains("accessKey=" + ActuatorRedactor.MASK));
        assertFalse(accessKey.contains("AKIA123"));
    }

    @Test
    public void testMaskDoesNotLeakLength() {
        String shortValue = redactor.redactValue("@sec:abc");
        String longValue = redactor.redactValue("@sec:" + "x".repeat(100));
        assertEquals(ActuatorRedactor.MASK, shortValue);
        assertEquals(ActuatorRedactor.MASK, longValue);
        assertEquals(3, longValue.length());
    }

    @Test
    public void testJsonTree() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("name", "demo");
        root.put("password", "sentinel-password");
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("apiKey", "sentinel-api-key");
        nested.put("url", "https://user:pass@example.com/x");
        root.put("nested", nested);
        root.put("items", Arrays.asList("plain", "token=abc123"));

        ActuatorRedactor.RedactionResult<Object> result = redactor.redactJson(root);
        String json = JsonTool.serialize(result.getValue(), true);

        assertFalse(json.contains("sentinel-password"), json);
        assertFalse(json.contains("sentinel-api-key"), json);
        assertFalse(json.contains("user:pass"), json);
        assertFalse(json.contains("abc123"), json);
        assertTrue(json.contains("password"), "masked field names must still be returned");
        assertTrue(json.contains("apiKey"), "masked field names must still be returned");
        assertEquals(ActuatorRedactor.MODE_STRUCTURED, result.getMode());
        assertEquals(4, result.getRedactedCount());
    }

    @Test
    public void testSecretPropertyListAndMapDescendantsMasked() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("secret", Arrays.asList("a", "b"));
        root.put("credential", Map.of("user", "u", "pass", "p"));

        ActuatorRedactor.RedactionResult<Object> result = redactor.redactJson(root);
        String json = JsonTool.serialize(result.getValue(), true);
        assertFalse(json.contains("\"a\""), json);
        assertFalse(json.contains("\"p\""), json);
        assertTrue(json.contains("credential"));
        assertEquals(2, result.getRedactedCount());
    }

    @Test
    public void testXmlTree() {
        String xml = "<beans><bean class=\"io.nop.Demo\">"
                + "<property name=\"password\" value=\"sentinel-password\"/>"
                + "<property name=\"url\" value=\"jdbc:mysql://user:pass@host/db\"/>"
                + "<property name=\"secret\"><list><value>sentinel-data</value></list></property>"
                + "<constructor-arg index=\"0\" value=\"sentinel-ctor\"/>"
                + "<constructor-arg index=\"1\" ref=\"someBean\"/>"
                + "</bean></beans>";

        ActuatorRedactor.RedactionResult<String> result = redactor.redactXml(xml);
        String redacted = result.getValue();

        assertFalse(redacted.contains("sentinel-password"), redacted);
        assertFalse(redacted.contains("user:pass"), redacted);
        assertFalse(redacted.contains("sentinel-data"), redacted);
        assertFalse(redacted.contains("sentinel-ctor"), redacted);
        assertTrue(redacted.contains("ref=\"someBean\""), "ref must be preserved: " + redacted);
        assertTrue(redacted.contains("index=\"0\""), "constructor-arg index must be preserved: " + redacted);
        assertTrue(redacted.contains("class=\"io.nop.Demo\""), "bean class must be preserved: " + redacted);
        assertTrue(redacted.contains("host/db"), "url host must be preserved: " + redacted);
        assertEquals(ActuatorRedactor.MODE_STRUCTURED, result.getMode());
        assertTrue(result.getRedactedCount() >= 4);
    }

    @Test
    public void testXmlPropertyValueInheritsName() {
        String xml = "<beans><bean><property name=\"foo\" value=\"plain\"/>"
                + "<property name=\"encryptKey\" value=\"sentinel\"/></bean></beans>";
        String redacted = redactor.redactXml(xml).getValue();
        assertTrue(redacted.contains("value=\"plain\""), redacted);
        assertFalse(redacted.contains("sentinel"), redacted);
    }

    @Test
    public void testTruncatedXmlDegradesToBestEffortText() {
        ActuatorRedactor.RedactionResult<String> result = redactor.redactXml("<beans><bean password=abc");
        assertEquals(ActuatorRedactor.MODE_BEST_EFFORT_TEXT, result.getMode());
        assertFalse(result.getValue().contains("abc"), result.getValue());
    }

    @Test
    public void testExtraNameTokensConfigured() {
        assertFalse(redactor.matchesSecretName("licenseKey"));

        io.nop.core.unittest.BaseTestCase.setTestConfig(CFG_ACTUATOR_REDACT_EXTRA_NAME_TOKENS.getName(),
                "licensekey");
        assertTrue(redactor.matchesSecretName("licenseKey"), "extra token must extend the token set");
        assertTrue(redactor.matchesSecretName("my.license_key"));
    }

    @Test
    public void testNoUnmaskSwitch() {
        assertTrue(redactor.redactValue("password=abc").contains(ActuatorRedactor.MASK));
    }
}
