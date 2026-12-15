
package io.nop.code.service.entity;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.biz.crud.CrudBizModel;

import io.nop.code.biz.INopCodeDataFlowBiz;
import io.nop.code.dao.entity.NopCodeDataFlow;

@BizModel("NopCodeDataFlow")
public class NopCodeDataFlowBizModel extends CrudBizModel<NopCodeDataFlow> implements INopCodeDataFlowBiz{
    public NopCodeDataFlowBizModel(){
        setEntityName(NopCodeDataFlow.class.getName());
    }
}
