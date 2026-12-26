package io.nop.ai.core.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.ai.core.model.AiPricingModelModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/ai/ai-pricing.xdef <p>
 * 
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _AiPricingModelModel extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: inputPrice
     * 
     */
    private double _inputPrice ;
    
    /**
     *  
     * xml name: model
     * 
     */
    private java.lang.String _model ;
    
    /**
     *  
     * xml name: outputPrice
     * 
     */
    private double _outputPrice ;
    
    /**
     *  
     * xml name: priceUnit
     * 
     */
    private java.lang.String _priceUnit ;
    
    /**
     *  
     * xml name: provider
     * 
     */
    private java.lang.String _provider ;
    
    /**
     *  
     * xml name: slots
     * 
     */
    private java.util.List<io.nop.ai.core.model.AiPricingSlotModel> _slots = java.util.Collections.emptyList();
    
    /**
     * 
     * xml name: inputPrice
     *  
     */
    
    public double getInputPrice(){
      return _inputPrice;
    }

    
    public void setInputPrice(double value){
        checkAllowChange();
        
        this._inputPrice = value;
           
    }

    
    /**
     * 
     * xml name: model
     *  
     */
    
    public java.lang.String getModel(){
      return _model;
    }

    
    public void setModel(java.lang.String value){
        checkAllowChange();
        
        this._model = value;
           
    }

    
    /**
     * 
     * xml name: outputPrice
     *  
     */
    
    public double getOutputPrice(){
      return _outputPrice;
    }

    
    public void setOutputPrice(double value){
        checkAllowChange();
        
        this._outputPrice = value;
           
    }

    
    /**
     * 
     * xml name: priceUnit
     *  
     */
    
    public java.lang.String getPriceUnit(){
      return _priceUnit;
    }

    
    public void setPriceUnit(java.lang.String value){
        checkAllowChange();
        
        this._priceUnit = value;
           
    }

    
    /**
     * 
     * xml name: provider
     *  
     */
    
    public java.lang.String getProvider(){
      return _provider;
    }

    
    public void setProvider(java.lang.String value){
        checkAllowChange();
        
        this._provider = value;
           
    }

    
    /**
     * 
     * xml name: slots
     *  
     */
    
    public java.util.List<io.nop.ai.core.model.AiPricingSlotModel> getSlots(){
      return _slots;
    }

    
    public void setSlots(java.util.List<io.nop.ai.core.model.AiPricingSlotModel> value){
        checkAllowChange();
        
        this._slots = value;
           
    }

    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
           this._slots = io.nop.api.core.util.FreezeHelper.deepFreeze(this._slots);
            
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("inputPrice",this.getInputPrice());
        out.putNotNull("model",this.getModel());
        out.putNotNull("outputPrice",this.getOutputPrice());
        out.putNotNull("priceUnit",this.getPriceUnit());
        out.putNotNull("provider",this.getProvider());
        out.putNotNull("slots",this.getSlots());
    }

    public AiPricingModelModel cloneInstance(){
        AiPricingModelModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(AiPricingModelModel instance){
        super.copyTo(instance);
        
        instance.setInputPrice(this.getInputPrice());
        instance.setModel(this.getModel());
        instance.setOutputPrice(this.getOutputPrice());
        instance.setPriceUnit(this.getPriceUnit());
        instance.setProvider(this.getProvider());
        instance.setSlots(this.getSlots());
    }

    protected AiPricingModelModel newInstance(){
        return (AiPricingModelModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
