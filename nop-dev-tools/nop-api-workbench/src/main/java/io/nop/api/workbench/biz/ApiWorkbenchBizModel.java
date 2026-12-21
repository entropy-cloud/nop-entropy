/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.biz;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Description;
import io.nop.api.workbench.ApiWorkbenchConstants;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Capability probe for the workbench UI (design 02-api-contract). Extended by
 * later work items with schema/bizTree/proxy endpoints.
 */
@BizModel(ApiWorkbenchConstants.BIZ_OBJ_NAME)
public class ApiWorkbenchBizModel {

    @Description("工作台能力探测")
    @BizQuery
    public Map<String, Object> capabilities() {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("graphqlEnabled", true);
        ret.put("restEnabled", true);
        ret.put("proxyEnabled", false);
        ret.put("trustedHostLimit", 0);
        return ret;
    }
}
