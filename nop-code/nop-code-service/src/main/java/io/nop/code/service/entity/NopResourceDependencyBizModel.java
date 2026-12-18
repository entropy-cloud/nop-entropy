
package io.nop.code.service.entity;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.biz.crud.CrudBizModel;

import io.nop.code.biz.INopResourceDependencyBiz;
import io.nop.code.dao.entity.NopResourceDependency;

@BizModel("NopResourceDependency")
public class NopResourceDependencyBizModel extends CrudBizModel<NopResourceDependency> implements INopResourceDependencyBiz{
    public NopResourceDependencyBizModel(){
        setEntityName(NopResourceDependency.class.getName());
    }
}
