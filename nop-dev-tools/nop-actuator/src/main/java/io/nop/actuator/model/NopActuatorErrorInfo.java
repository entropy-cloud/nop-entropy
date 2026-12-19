/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Error information safe to return to a caller (design §6.4): an error code and a short English message with
 * no stack trace and no file content.
 */
@DataBean
public class NopActuatorErrorInfo {
    private String code;
    private String message;

    public NopActuatorErrorInfo() {
    }

    public NopActuatorErrorInfo(String code, String message) {
        this.code = code;
        this.message = message;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
