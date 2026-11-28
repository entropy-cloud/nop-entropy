package io.nop.stream.flow.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.stream.flow.model.StreamTransformModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/stream/stream.xdef <p>
 * WI8 DSL v2：as 声明输出命名流（边 id = 数据通道身份），input 绑定输入
 * 命名流——显式 DAG 绑定，不依赖位置性边序（stream-dsl-design §2/§3.1）
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _StreamTransformModel extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: as
     * 
     */
    private java.lang.String _as ;
    
    /**
     *  
     * xml name: bean
     * 
     */
    private java.lang.String _bean ;
    
    /**
     *  
     * xml name: description
     * 
     */
    private java.lang.String _description ;
    
    /**
     *  
     * xml name: id
     * 
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: input
     * 
     */
    private java.lang.String _input ;
    
    /**
     *  
     * xml name: name
     * 
     */
    private java.lang.String _name ;
    
    /**
     *  
     * xml name: parallelism
     * 
     */
    private java.lang.Integer _parallelism ;
    
    /**
     * 
     * xml name: as
     *  
     */
    
    public java.lang.String getAs(){
      return _as;
    }

    
    public void setAs(java.lang.String value){
        checkAllowChange();
        
        this._as = value;
           
    }

    
    /**
     * 
     * xml name: bean
     *  
     */
    
    public java.lang.String getBean(){
      return _bean;
    }

    
    public void setBean(java.lang.String value){
        checkAllowChange();
        
        this._bean = value;
           
    }

    
    /**
     * 
     * xml name: description
     *  
     */
    
    public java.lang.String getDescription(){
      return _description;
    }

    
    public void setDescription(java.lang.String value){
        checkAllowChange();
        
        this._description = value;
           
    }

    
    /**
     * 
     * xml name: id
     *  
     */
    
    public java.lang.String getId(){
      return _id;
    }

    
    public void setId(java.lang.String value){
        checkAllowChange();
        
        this._id = value;
           
    }

    
    /**
     * 
     * xml name: input
     *  
     */
    
    public java.lang.String getInput(){
      return _input;
    }

    
    public void setInput(java.lang.String value){
        checkAllowChange();
        
        this._input = value;
           
    }

    
    /**
     * 
     * xml name: name
     *  
     */
    
    public java.lang.String getName(){
      return _name;
    }

    
    public void setName(java.lang.String value){
        checkAllowChange();
        
        this._name = value;
           
    }

    
    /**
     * 
     * xml name: parallelism
     *  
     */
    
    public java.lang.Integer getParallelism(){
      return _parallelism;
    }

    
    public void setParallelism(java.lang.Integer value){
        checkAllowChange();
        
        this._parallelism = value;
           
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
        
        out.putNotNull("as",this.getAs());
        out.putNotNull("bean",this.getBean());
        out.putNotNull("description",this.getDescription());
        out.putNotNull("id",this.getId());
        out.putNotNull("input",this.getInput());
        out.putNotNull("name",this.getName());
        out.putNotNull("parallelism",this.getParallelism());
    }

    public StreamTransformModel cloneInstance(){
        StreamTransformModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(StreamTransformModel instance){
        super.copyTo(instance);
        
        instance.setAs(this.getAs());
        instance.setBean(this.getBean());
        instance.setDescription(this.getDescription());
        instance.setId(this.getId());
        instance.setInput(this.getInput());
        instance.setName(this.getName());
        instance.setParallelism(this.getParallelism());
    }

    protected StreamTransformModel newInstance(){
        return (StreamTransformModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
