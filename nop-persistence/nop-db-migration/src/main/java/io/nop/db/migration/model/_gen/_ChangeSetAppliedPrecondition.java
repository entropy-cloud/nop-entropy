package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 指定 version 的迁移是否已应用（SUCCEEDED 或 MARKED_RAN）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _ChangeSetAppliedPrecondition extends io.nop.db.migration.model.DbPreconditionModel {
    
    /**
     *  
     * xml name: expect
     * 期望结果
     */
    private io.nop.db.migration.PreconditionExpect _expect ;
    
    /**
     *  
     * xml name: id
     * 
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: onFail
     * 失败动作，缺省 HALT
     */
    private io.nop.db.migration.PreconditionOnFail _onFail ;
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
    /**
     *  
     * xml name: version
     * 迁移版本（可重复迁移用稳定键 R__<description>）
     */
    private java.lang.String _version ;
    
    /**
     * 
     * xml name: expect
     *  期望结果
     */
    
    public io.nop.db.migration.PreconditionExpect getExpect(){
      return _expect;
    }

    
    public void setExpect(io.nop.db.migration.PreconditionExpect value){
        checkAllowChange();
        
        this._expect = value;
           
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
     * xml name: onFail
     *  失败动作，缺省 HALT
     */
    
    public io.nop.db.migration.PreconditionOnFail getOnFail(){
      return _onFail;
    }

    
    public void setOnFail(io.nop.db.migration.PreconditionOnFail value){
        checkAllowChange();
        
        this._onFail = value;
           
    }

    
    /**
     * 
     * xml name: 
     *  
     */
    
    public java.lang.String getType(){
      return _type;
    }

    
    public void setType(java.lang.String value){
        checkAllowChange();
        
        this._type = value;
           
    }

    
    /**
     * 
     * xml name: version
     *  迁移版本（可重复迁移用稳定键 R__<description>）
     */
    
    public java.lang.String getVersion(){
      return _version;
    }

    
    public void setVersion(java.lang.String value){
        checkAllowChange();
        
        this._version = value;
           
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
        
        out.putNotNull("expect",this.getExpect());
        out.putNotNull("id",this.getId());
        out.putNotNull("onFail",this.getOnFail());
        out.putNotNull("type",this.getType());
        out.putNotNull("version",this.getVersion());
    }

    public ChangeSetAppliedPrecondition cloneInstance(){
        ChangeSetAppliedPrecondition instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(ChangeSetAppliedPrecondition instance){
        super.copyTo(instance);
        
        instance.setExpect(this.getExpect());
        instance.setId(this.getId());
        instance.setOnFail(this.getOnFail());
        instance.setType(this.getType());
        instance.setVersion(this.getVersion());
    }

    protected ChangeSetAppliedPrecondition newInstance(){
        return (ChangeSetAppliedPrecondition) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
