package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 逻辑与：全部子条件满足时成立。至少 2 个子条件（块级 onFail 合成的根除外）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _AndPrecondition extends io.nop.db.migration.model.DbPreconditionModel {
    
    /**
     *  
     * xml name: id
     * 树内全局唯一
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
    private KeyedList<io.nop.db.migration.model.DbPreconditionModel> _preconditions = KeyedList.emptyList();
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
    /**
     * 
     * xml name: id
     *  树内全局唯一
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
    
    public java.util.List<io.nop.db.migration.model.DbPreconditionModel> getPreconditions(){
      return _preconditions;
    }

    
    public void setPreconditions(java.util.List<io.nop.db.migration.model.DbPreconditionModel> value){
        checkAllowChange();
        
        this._preconditions = KeyedList.fromList(value, io.nop.db.migration.model.DbPreconditionModel::getId);
           
    }

    
    public io.nop.db.migration.model.DbPreconditionModel getPrecondition(String name){
        return this._preconditions.getByKey(name);
    }

    public boolean hasPrecondition(String name){
        return this._preconditions.containsKey(name);
    }

    public void addPrecondition(io.nop.db.migration.model.DbPreconditionModel item) {
        checkAllowChange();
        java.util.List<io.nop.db.migration.model.DbPreconditionModel> list = this.getPreconditions();
        if (list == null || list.isEmpty()) {
            list = new KeyedList<>(io.nop.db.migration.model.DbPreconditionModel::getId);
            setPreconditions(list);
        }
        list.add(item);
    }
    
    public java.util.Set<String> keySet_preconditions(){
        return this._preconditions.keySet();
    }

    public boolean hasPreconditions(){
        return !this._preconditions.isEmpty();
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
        
           this._preconditions = io.nop.api.core.util.FreezeHelper.deepFreeze(this._preconditions);
            
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("id",this.getId());
        out.putNotNull("onFail",this.getOnFail());
        out.putNotNull("preconditions",this.getPreconditions());
        out.putNotNull("type",this.getType());
    }

    public AndPrecondition cloneInstance(){
        AndPrecondition instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(AndPrecondition instance){
        super.copyTo(instance);
        
        instance.setId(this.getId());
        instance.setOnFail(this.getOnFail());
        instance.setPreconditions(this.getPreconditions());
        instance.setType(this.getType());
    }

    protected AndPrecondition newInstance(){
        return (AndPrecondition) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
