
package io.nop.ai.service.entity;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.biz.crud.CrudBizModel;

import io.nop.ai.biz.INopAiQuotaWalletBiz;
import io.nop.ai.dao.entity.NopAiQuotaWallet;

@BizModel("NopAiQuotaWallet")
public class NopAiQuotaWalletBizModel extends CrudBizModel<NopAiQuotaWallet> implements INopAiQuotaWalletBiz{
    public NopAiQuotaWalletBizModel(){
        setEntityName(NopAiQuotaWallet.class.getName());
    }
}
