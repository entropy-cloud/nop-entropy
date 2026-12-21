
package io.nop.code.service.entity;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.biz.crud.CrudBizModel;

import io.nop.code.biz.INopCodeSymbolAliasBiz;
import io.nop.code.dao.entity.NopCodeSymbolAlias;

@BizModel("NopCodeSymbolAlias")
public class NopCodeSymbolAliasBizModel extends CrudBizModel<NopCodeSymbolAlias> implements INopCodeSymbolAliasBiz{
    public NopCodeSymbolAliasBizModel(){
        setEntityName(NopCodeSymbolAlias.class.getName());
    }
}
