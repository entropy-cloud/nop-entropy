package io.nop.code.biz;

import io.nop.api.core.annotations.biz.BizMutation;
import io.nop.api.core.annotations.core.Name;
import io.nop.code.dao.dto.ExternalStoreImportResult;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.core.context.IServiceContext;
import io.nop.orm.biz.ICrudBiz;
public interface INopCodeIndexBiz extends ICrudBiz<NopCodeIndex>{

    @BizMutation
    ExternalStoreImportResult importExternalStore(
            @Name("indexId") String indexId,
            @Name("jsonPath") String jsonPath,
            IServiceContext context);

}
