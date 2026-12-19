/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;

/**
 * WI3 端到端测试用 @BizModel bean（Plan 2636）：验证 @BizModel bean action 与 xbiz
 * action 同链覆盖（WI2 裁定的覆盖面在账本路径同样成立）。
 */
@BizModel("RecorderE2E")
public class RecorderE2EBizModel {
    @BizQuery
    public String query(@io.nop.api.core.annotations.core.Name("id") String id) {
        return "ret_" + id;
    }
}
