package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.EqlChange;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 执行一条 EQL DML（insert / upsert / update / delete）。
 * 拒绝 select 与 DDL；恰好一条语句；不得是事务控制语句。
 * 经 IOrmTemplate / IOrmSession 执行（无 ORM 运行时的入口在计划阶段拒绝）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _EqlChange extends io.nop.db.migration.model.DbChangeModel {
    
    /**
     *  
     * xml name: body
     * 
     */
    private java.lang.String _body ;
    
    /**
     *  
     * xml name: id
     * 
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
    /**
     * 
     * xml name: body
     *  
     */
    
    public java.lang.String getBody(){
      return _body;
    }

    
    public void setBody(java.lang.String value){
        checkAllowChange();
        
        this._body = value;
           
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
        
        out.putNotNull("body",this.getBody());
        out.putNotNull("id",this.getId());
        out.putNotNull("type",this.getType());
    }

    public EqlChange cloneInstance(){
        EqlChange instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(EqlChange instance){
        super.copyTo(instance);
        
        instance.setBody(this.getBody());
        instance.setId(this.getId());
        instance.setType(this.getType());
    }

    protected EqlChange newInstance(){
        return (EqlChange) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
