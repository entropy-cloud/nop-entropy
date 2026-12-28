package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.SqlFileChange;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 外部 SQL 文件变更（v3 WI2）。path 的资源空间/路径防护/指纹规则与 loadData 相同。
 * splitStatements / stripComments 沿 SqlChange 语义，缺省 true/false；
 * dbTypeFilter 是逗号分隔的方言名集合（空=全部方言，非空时只有匹配方言才执行）。
 * 账本以文件指纹 exactly-once；漂移为类型化失败。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _SqlFileChange extends io.nop.db.migration.model.DbChangeModel {
    
    /**
     *  
     * xml name: dbTypeFilter
     * 
     */
    private java.util.Set<java.lang.String> _dbTypeFilter ;
    
    /**
     *  
     * xml name: id
     * 
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: path
     * 
     */
    private java.lang.String _path ;
    
    /**
     *  
     * xml name: relativeToMigrationFile
     * 
     */
    private boolean _relativeToMigrationFile  = false;
    
    /**
     *  
     * xml name: splitStatements
     * 
     */
    private boolean _splitStatements  = true;
    
    /**
     *  
     * xml name: stripComments
     * 
     */
    private boolean _stripComments  = false;
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
    /**
     * 
     * xml name: dbTypeFilter
     *  
     */
    
    public java.util.Set<java.lang.String> getDbTypeFilter(){
      return _dbTypeFilter;
    }

    
    public void setDbTypeFilter(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._dbTypeFilter = value;
           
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
     * xml name: path
     *  
     */
    
    public java.lang.String getPath(){
      return _path;
    }

    
    public void setPath(java.lang.String value){
        checkAllowChange();
        
        this._path = value;
           
    }

    
    /**
     * 
     * xml name: relativeToMigrationFile
     *  
     */
    
    public boolean isRelativeToMigrationFile(){
      return _relativeToMigrationFile;
    }

    
    public void setRelativeToMigrationFile(boolean value){
        checkAllowChange();
        
        this._relativeToMigrationFile = value;
           
    }

    
    /**
     * 
     * xml name: splitStatements
     *  
     */
    
    public boolean isSplitStatements(){
      return _splitStatements;
    }

    
    public void setSplitStatements(boolean value){
        checkAllowChange();
        
        this._splitStatements = value;
           
    }

    
    /**
     * 
     * xml name: stripComments
     *  
     */
    
    public boolean isStripComments(){
      return _stripComments;
    }

    
    public void setStripComments(boolean value){
        checkAllowChange();
        
        this._stripComments = value;
           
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
        
        out.putNotNull("dbTypeFilter",this.getDbTypeFilter());
        out.putNotNull("id",this.getId());
        out.putNotNull("path",this.getPath());
        out.putNotNull("relativeToMigrationFile",this.isRelativeToMigrationFile());
        out.putNotNull("splitStatements",this.isSplitStatements());
        out.putNotNull("stripComments",this.isStripComments());
        out.putNotNull("type",this.getType());
    }

    public SqlFileChange cloneInstance(){
        SqlFileChange instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(SqlFileChange instance){
        super.copyTo(instance);
        
        instance.setDbTypeFilter(this.getDbTypeFilter());
        instance.setId(this.getId());
        instance.setPath(this.getPath());
        instance.setRelativeToMigrationFile(this.isRelativeToMigrationFile());
        instance.setSplitStatements(this.isSplitStatements());
        instance.setStripComments(this.isStripComments());
        instance.setType(this.getType());
    }

    protected SqlFileChange newInstance(){
        return (SqlFileChange) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
