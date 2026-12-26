package io.nop.ai.core.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.ai.core.model.AiPricingConfig;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/ai/ai-pricing.xdef <p>
 * 默认配置文件路径：/nop/ai/pricing/_default.pricing.xml（opt-in：无文件 = 无定价视图 = 零回归直通）。
 * 通过 llm.register-model.xml 的 xdsl-loader fileType="pricing.xml" 注册，可经
 * ResourceComponentManager.loadComponentModel 加载，并随平台模型缓存 check-changed
 * 机制自动热更新（与 model-class.xml 同机制，无独立刷新通道）。
 * 定价层级：provider 级缺省价 + (provider, model) 覆盖价（与 llm.xdef 账号层级语义同构）。
 * 缺表直通语义（D1）：配置中未命中的 (provider, model) = 该候选无成本视图，
 * 不参与成本排序，行为等同现状，不 fail——计价缺失不构成不可用。
 * 时段 slot 节点定义复用同目录 pricing-slot.xdef（xdef:ref，同 xdef 内不允许重复 xdef:name）。
 * 时段 slot 语义（D3）：有序 list，请求时点命中决定成本倍率；区间含 begin 不含 end；
 * days 缺省 = 全周；无命中 slot = multiplier 1.0。时区由调用方按
 * nop.ai.gateway.cost.timezone 配置键折算后传入（D10）。
 * 字段语义：
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _AiPricingConfig extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  (provider, model) 级覆盖价，字段与 provider 级同构，覆盖优先
     * xml name: models
     * 
     */
    private java.util.List<io.nop.ai.core.model.AiPricingModelModel> _models = java.util.Collections.emptyList();
    
    /**
     *  provider 级缺省价
     * xml name: providers
     * 
     */
    private java.util.List<io.nop.ai.core.model.AiPricingProviderModel> _providers = java.util.Collections.emptyList();
    
    /**
     * (provider, model) 级覆盖价，字段与 provider 级同构，覆盖优先
     * xml name: models
     *  
     */
    
    public java.util.List<io.nop.ai.core.model.AiPricingModelModel> getModels(){
      return _models;
    }

    
    public void setModels(java.util.List<io.nop.ai.core.model.AiPricingModelModel> value){
        checkAllowChange();
        
        this._models = value;
           
    }

    
    /**
     * provider 级缺省价
     * xml name: providers
     *  
     */
    
    public java.util.List<io.nop.ai.core.model.AiPricingProviderModel> getProviders(){
      return _providers;
    }

    
    public void setProviders(java.util.List<io.nop.ai.core.model.AiPricingProviderModel> value){
        checkAllowChange();
        
        this._providers = value;
           
    }

    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
           this._models = io.nop.api.core.util.FreezeHelper.deepFreeze(this._models);
            
           this._providers = io.nop.api.core.util.FreezeHelper.deepFreeze(this._providers);
            
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("models",this.getModels());
        out.putNotNull("providers",this.getProviders());
    }

    public AiPricingConfig cloneInstance(){
        AiPricingConfig instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(AiPricingConfig instance){
        super.copyTo(instance);
        
        instance.setModels(this.getModels());
        instance.setProviders(this.getProviders());
    }

    protected AiPricingConfig newInstance(){
        return (AiPricingConfig) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
