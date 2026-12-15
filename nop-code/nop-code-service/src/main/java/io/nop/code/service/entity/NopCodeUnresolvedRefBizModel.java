
package io.nop.code.service.entity;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.biz.crud.CrudBizModel;

import io.nop.code.biz.INopCodeUnresolvedRefBiz;
import io.nop.code.dao.entity.NopCodeUnresolvedRef;

@BizModel("NopCodeUnresolvedRef")
public class NopCodeUnresolvedRefBizModel extends CrudBizModel<NopCodeUnresolvedRef> implements INopCodeUnresolvedRefBiz{
    public NopCodeUnresolvedRefBizModel(){
        setEntityName(NopCodeUnresolvedRef.class.getName());
    }
}
