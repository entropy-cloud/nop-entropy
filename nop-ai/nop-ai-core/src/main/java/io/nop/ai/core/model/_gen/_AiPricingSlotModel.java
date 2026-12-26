package io.nop.ai.core.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.ai.core.model.AiPricingSlotModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/ai/pricing-slot.xdef <p>
 * 被 ai-pricing.xdef 的 provider 级与 model 级 slots 复用（xdef:ref，先例
 * orm.xdef → entity.xdef / record-file.xdef → record-simple-field.xdef）。
 * 单独成文件是因为同一 xdef 文件内不允许重复 xdef:name（同节点类型被两处引用）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _AiPricingSlotModel extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: begin
     * /@end  HH:mm 时段区间（含 begin 不含 end），必填
     */
    private java.lang.String _begin ;
    
    /**
     *  
     * xml name: days
     * 可选 csv 星期（如 Mon,Tue），缺省全周
     */
    private java.util.Set<java.lang.String> _days ;
    
    /**
     *  
     * xml name: end
     * 
     */
    private java.lang.String _end ;
    
    /**
     *  
     * xml name: multiplier
     * 该时段成本倍率（double，缺省 1.0）。xdef 只做结构校验，不做数值范围
     * 约束；负值等语义校验由 Phase 2 解析 helper 加载时 fail-fast 统一兜底
     */
    private java.lang.Double _multiplier ;
    
    /**
     * 
     * xml name: begin
     *  /@end  HH:mm 时段区间（含 begin 不含 end），必填
     */
    
    public java.lang.String getBegin(){
      return _begin;
    }

    
    public void setBegin(java.lang.String value){
        checkAllowChange();
        
        this._begin = value;
           
    }

    
    /**
     * 
     * xml name: days
     *  可选 csv 星期（如 Mon,Tue），缺省全周
     */
    
    public java.util.Set<java.lang.String> getDays(){
      return _days;
    }

    
    public void setDays(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._days = value;
           
    }

    
    /**
     * 
     * xml name: end
     *  
     */
    
    public java.lang.String getEnd(){
      return _end;
    }

    
    public void setEnd(java.lang.String value){
        checkAllowChange();
        
        this._end = value;
           
    }

    
    /**
     * 
     * xml name: multiplier
     *  该时段成本倍率（double，缺省 1.0）。xdef 只做结构校验，不做数值范围
     * 约束；负值等语义校验由 Phase 2 解析 helper 加载时 fail-fast 统一兜底
     */
    
    public java.lang.Double getMultiplier(){
      return _multiplier;
    }

    
    public void setMultiplier(java.lang.Double value){
        checkAllowChange();
        
        this._multiplier = value;
           
    }

    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("begin",this.getBegin());
        out.putNotNull("days",this.getDays());
        out.putNotNull("end",this.getEnd());
        out.putNotNull("multiplier",this.getMultiplier());
    }

    public AiPricingSlotModel cloneInstance(){
        AiPricingSlotModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(AiPricingSlotModel instance){
        super.copyTo(instance);
        
        instance.setBegin(this.getBegin());
        instance.setDays(this.getDays());
        instance.setEnd(this.getEnd());
        instance.setMultiplier(this.getMultiplier());
    }

    protected AiPricingSlotModel newInstance(){
        return (AiPricingSlotModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
