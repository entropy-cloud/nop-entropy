package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.LoadDataColumnModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _LoadDataColumnModel extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: header
     * 
     */
    private java.lang.String _header ;
    
    /**
     *  
     * xml name: index
     * 
     */
    private java.lang.Integer _index ;
    
    /**
     *  
     * xml name: name
     * 
     */
    private java.lang.String _name ;
    
    /**
     *  
     * xml name: optional
     * 
     */
    private java.lang.Boolean _optional ;
    
    /**
     *  
     * xml name: type
     * 
     */
    private io.nop.db.migration.LoadDataColumnType _type ;
    
    /**
     * 
     * xml name: header
     *  
     */
    
    public java.lang.String getHeader(){
      return _header;
    }

    
    public void setHeader(java.lang.String value){
        checkAllowChange();
        
        this._header = value;
           
    }

    
    /**
     * 
     * xml name: index
     *  
     */
    
    public java.lang.Integer getIndex(){
      return _index;
    }

    
    public void setIndex(java.lang.Integer value){
        checkAllowChange();
        
        this._index = value;
           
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
     * xml name: optional
     *  
     */
    
    public java.lang.Boolean getOptional(){
      return _optional;
    }

    
    public void setOptional(java.lang.Boolean value){
        checkAllowChange();
        
        this._optional = value;
           
    }

    
    /**
     * 
     * xml name: type
     *  
     */
    
    public io.nop.db.migration.LoadDataColumnType getType(){
      return _type;
    }

    
    public void setType(io.nop.db.migration.LoadDataColumnType value){
        checkAllowChange();
        
        this._type = value;
           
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
        
        out.putNotNull("header",this.getHeader());
        out.putNotNull("index",this.getIndex());
        out.putNotNull("name",this.getName());
        out.putNotNull("optional",this.getOptional());
        out.putNotNull("type",this.getType());
    }

    public LoadDataColumnModel cloneInstance(){
        LoadDataColumnModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(LoadDataColumnModel instance){
        super.copyTo(instance);
        
        instance.setHeader(this.getHeader());
        instance.setIndex(this.getIndex());
        instance.setName(this.getName());
        instance.setOptional(this.getOptional());
        instance.setType(this.getType());
    }

    protected LoadDataColumnModel newInstance(){
        return (LoadDataColumnModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
