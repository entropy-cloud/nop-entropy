/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import io.nop.actuator.model.NopActuatorErrorInfo;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.Test;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_DEFAULT_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_PAGE_SIZE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins the P2 minor fixes: the config mask reason is classified by the redactor's own inline
 * credential rule (single source of truth), load errors never leak paths or raw I/O messages, and
 * numeric configs fail fast at startup.
 */
public class TestActuatorCollectSanitization {
    private final ActuatorRedactor redactor = new ActuatorRedactor();

    @Test
    public void testMaskReasonUsesRedactorInlineRuleCaseInsensitively() {
        assertEquals(ActuatorConfigCollector.MASK_EMBEDDED_CREDENTIAL,
                ActuatorConfigCollector.shapeMask(redactor, "jdbc:pg://db Password=hunter2"));
        assertEquals(ActuatorConfigCollector.MASK_EMBEDDED_CREDENTIAL,
                ActuatorConfigCollector.shapeMask(redactor, "accessKey=AKIA123"));
        assertEquals(ActuatorConfigCollector.MASK_EMBEDDED_CREDENTIAL,
                ActuatorConfigCollector.shapeMask(redactor, "client_secret='abc'"));
        assertEquals(ActuatorConfigCollector.MASK_URL_USERINFO,
                ActuatorConfigCollector.shapeMask(redactor, "mysql://root:p@host/db"));
        assertEquals(ActuatorConfigCollector.MASK_SECRET_SHAPE,
                ActuatorConfigCollector.shapeMask(redactor, "eyJhbGciOiJI.aPayload.bSig"));
        assertEquals(null, ActuatorConfigCollector.shapeMask(redactor, "plain value"));
    }

    @Test
    public void testLoadErrorMasksNonNopExceptionMessage() {
        NopActuatorErrorInfo info = ActuatorModelCollector.errorInfo(
                new RuntimeException("file leak /secret/path/x.yaml: boom"), redactor);
        assertEquals("nop.err.actuator.read-failed", info.getCode());
        assertEquals("Failed to load model", info.getMessage());
    }

    @Test
    public void testLoadErrorStripsFileUriAndRedactsNopExceptionMessage() {
        // NopException messages carry SourceLocation/file URIs; the sanitization must strip the URI
        // and redact inline credentials before the message reaches the caller.
        NopException e = new NopException(io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT) {
            @Override
            public String getMessage() {
                return "parse failed at token=abc secret line, resource file:/data/vfs/app.beans.xml tail";
            }
        };
        NopActuatorErrorInfo info = ActuatorModelCollector.errorInfo(e, redactor);
        assertEquals("nop.err.actuator.invalid-argument", info.getCode());
        assertFalse(info.getMessage().contains("file:/"));
        assertFalse(info.getMessage().contains("abc"));
        assertFalse(info.getMessage().contains("/data/vfs"));
    }

    @Test
    public void testRuntimeFailsFastOnNonPositiveConfig() {
        BaseTestCase.setTestConfig(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.getName(), 0);
        try {
            assertThrows(NopException.class, ActuatorRuntime::new);
        } finally {
            BaseTestCase.clearTestConfig(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.getName());
        }

        BaseTestCase.setTestConfig(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.getName(), 999);
        try {
            BaseTestCase.setTestConfig(CFG_ACTUATOR_MAX_PAGE_SIZE.getName(), 200);
            try {
                assertThrows(NopException.class, ActuatorRuntime::new);
            } finally {
                BaseTestCase.clearTestConfig(CFG_ACTUATOR_MAX_PAGE_SIZE.getName());
            }
        } finally {
            BaseTestCase.clearTestConfig(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.getName());
        }
    }
}
