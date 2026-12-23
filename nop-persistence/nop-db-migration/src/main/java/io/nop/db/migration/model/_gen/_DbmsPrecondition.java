package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.DbmsPrecondition;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 当前数据库方言是否在集合内（经 DbTypeNames 归一：sqlserver == mssql）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _DbmsPrecondition extends io.nop.db.migration.model.DbPreconditionModel {
    
    /**
     *  
     * xml name: dbTypes
     * 数据库类型集合（逗号分隔）
     */
    private java.util.Set<java.lang.String> _dbTypes ;
    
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
     * xml name: dbTypes
     *  数据库类型集合（逗号分隔）
     */
    
    public java.util.Set<java.lang.String> getDbTypes(){
      return _dbTypes;
    }

    
    public void setDbTypes(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._dbTypes = value;
           
    }

    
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
        
        out.putNotNull("dbTypes",this.getDbTypes());
        out.putNotNull("expect",this.getExpect());
        out.putNotNull("id",this.getId());
        out.putNotNull("onFail",this.getOnFail());
        out.putNotNull("type",this.getType());
    }

    public DbmsPrecondition cloneInstance(){
        DbmsPrecondition instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(DbmsPrecondition instance){
        super.copyTo(instance);
        
        instance.setDbTypes(this.getDbTypes());
        instance.setExpect(this.getExpect());
        instance.setId(this.getId());
        instance.setOnFail(this.getOnFail());
        instance.setType(this.getType());
    }

    protected DbmsPrecondition newInstance(){
        return (DbmsPrecondition) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
