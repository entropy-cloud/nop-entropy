
package io.nop.ai.service.entity;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.biz.crud.CrudBizModel;

import io.nop.ai.biz.INopAiGatewayTokenBiz;
import io.nop.ai.dao.entity.NopAiGatewayToken;

@BizModel("NopAiGatewayToken")
public class NopAiGatewayTokenBizModel extends CrudBizModel<NopAiGatewayToken> implements INopAiGatewayTokenBiz{
    public NopAiGatewayTokenBizModel(){
        setEntityName(NopAiGatewayToken.class.getName());
    }
}
