package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.RowCountPrecondition;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 检查表行数范围：min <= COUNT(*) <= max（min / max 至少一个）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _RowCountPrecondition extends io.nop.db.migration.model.DbPreconditionModel {
    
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
     * xml name: max
     * 最大行数（含）
     */
    private java.lang.Long _max ;
    
    /**
     *  
     * xml name: min
     * 最小行数（含）
     */
    private java.lang.Long _min ;
    
    /**
     *  
     * xml name: onFail
     * 失败动作，缺省 HALT
     */
    private io.nop.db.migration.PreconditionOnFail _onFail ;
    
    /**
     *  
     * xml name: schemaName
     * 模式名（可选）
     */
    private java.lang.String _schemaName ;
    
    /**
     *  
     * xml name: tableName
     * 表名
     */
    private java.lang.String _tableName ;
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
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
     * xml name: max
     *  最大行数（含）
     */
    
    public java.lang.Long getMax(){
      return _max;
    }

    
    public void setMax(java.lang.Long value){
        checkAllowChange();
        
        this._max = value;
           
    }

    
    /**
     * 
     * xml name: min
     *  最小行数（含）
     */
    
    public java.lang.Long getMin(){
      return _min;
    }

    
    public void setMin(java.lang.Long value){
        checkAllowChange();
        
        this._min = value;
           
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
     * xml name: schemaName
     *  模式名（可选）
     */
    
    public java.lang.String getSchemaName(){
      return _schemaName;
    }

    
    public void setSchemaName(java.lang.String value){
        checkAllowChange();
        
        this._schemaName = value;
           
    }

    
    /**
     * 
     * xml name: tableName
     *  表名
     */
    
    public java.lang.String getTableName(){
      return _tableName;
    }

    
    public void setTableName(java.lang.String value){
        checkAllowChange();
        
        this._tableName = value;
           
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
        
        out.putNotNull("expect",this.getExpect());
        out.putNotNull("id",this.getId());
        out.putNotNull("max",this.getMax());
        out.putNotNull("min",this.getMin());
        out.putNotNull("onFail",this.getOnFail());
        out.putNotNull("schemaName",this.getSchemaName());
        out.putNotNull("tableName",this.getTableName());
        out.putNotNull("type",this.getType());
    }

    public RowCountPrecondition cloneInstance(){
        RowCountPrecondition instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(RowCountPrecondition instance){
        super.copyTo(instance);
        
        instance.setExpect(this.getExpect());
        instance.setId(this.getId());
        instance.setMax(this.getMax());
        instance.setMin(this.getMin());
        instance.setOnFail(this.getOnFail());
        instance.setSchemaName(this.getSchemaName());
        instance.setTableName(this.getTableName());
        instance.setType(this.getType());
    }

    protected RowCountPrecondition newInstance(){
        return (RowCountPrecondition) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
