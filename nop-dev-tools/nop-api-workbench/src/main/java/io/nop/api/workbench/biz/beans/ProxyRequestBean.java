/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.biz.beans;

import java.util.List;
import java.util.Map;

/**
 * Request of the {@code ApiWorkbench__proxy} mutation (design 02-api-contract).
 */
public class ProxyRequestBean {
    private String target;
    private String method;
    private Map<String, List<String>> headers;
    private byte[] body;

    public String getTarget() {
        return target;
    }

    public void setTarget(String target) {
        this.target = target;
    }

    public String getMethod() {
        return method;
    }

    public void setMethod(String method) {
        this.method = method;
    }

    public Map<String, List<String>> getHeaders() {
        return headers;
    }

    public void setHeaders(Map<String, List<String>> headers) {
        this.headers = headers;
    }

    public byte[] getBody() {
        return body;
    }

    public void setBody(byte[] body) {
        this.body = body;
    }
}
