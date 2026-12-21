package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 重命名表
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _RenameColumnChange extends io.nop.db.migration.model.DbChangeModel {
    
    /**
     *  
     * xml name: id
     * 
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: tableName
     * 表名
     */
    private java.lang.String _tableName ;
    
    /**
     *  
     * xml name: newColumnName
     * 新列名
     */
    private java.lang.String _newColumnName ;
    
    /**
     *  
     * xml name: columnName
     * 旧列名
     */
    private java.lang.String _columnName ;
    
    /**
     *  
     * xml name: schemaName
     * 模式名（可选）
     */
    private java.lang.String _schemaName ;
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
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
     * xml name: newColumnName
     *  新列名
     */
    
    public java.lang.String getNewColumnName(){
      return _newColumnName;
    }

    
    public void setNewColumnName(java.lang.String value){
        checkAllowChange();
        
        this._newColumnName = value;
           
    }

    
    /**
     * 
     * xml name: columnName
     *  旧列名
     */
    
    public java.lang.String getColumnName(){
      return _columnName;
    }

    
    public void setColumnName(java.lang.String value){
        checkAllowChange();
        
        this._columnName = value;
           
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
        
        out.putNotNull("id",this.getId());
        out.putNotNull("tableName",this.getTableName());
        out.putNotNull("newColumnName",this.getNewColumnName());
        out.putNotNull("columnName",this.getColumnName());
        out.putNotNull("schemaName",this.getSchemaName());
        out.putNotNull("type",this.getType());
    }

    public RenameColumnChange cloneInstance(){
        RenameColumnChange instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(RenameColumnChange instance){
        super.copyTo(instance);
        
        instance.setId(this.getId());
        instance.setTableName(this.getTableName());
        instance.setNewColumnName(this.getNewColumnName());
        instance.setColumnName(this.getColumnName());
        instance.setSchemaName(this.getSchemaName());
        instance.setType(this.getType());
    }

    protected RenameColumnChange newInstance(){
        return (RenameColumnChange) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
