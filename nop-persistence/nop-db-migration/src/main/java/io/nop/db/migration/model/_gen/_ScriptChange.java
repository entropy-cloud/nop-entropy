package io.nop.db.migration.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.ScriptChange;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/db-migration/migration.xdef <p>
 * 脚本变更（WI23）：一等可编程变更类型，XPL 动作（无 lang 选择器——body 即 xpl，
 * 多语言由 xpl 内部 c:script 组合承载（子节点模板形态），2026-12-27 用户裁定）。
 * <body> 正向体（与 SqlChange/EqlChange 同约定）；<compensate> 可选配对反向体
 * （声明可逆：回滚=执行 compensate；缺省=参与不可逆判定）。
 * body/compensate 为 xpl 域（装载期编译，fail-early）；plan/preview 报告编译产物的
 * sourceLocation（指回 migration.xml 出处，WI23 P3 方案 C），不重复记录脚本全文。
 * 作者契约三条（引擎不可验证，由评审/威胁模型承载）：
 * 1. dryRun="execute" 时脚本必须只读：isDryRun=true 注入的执行不得产生
 * 不可撤回副作用（design 04 零写入不变量的唯一显式 carve-out）。
 * 2. <compensate> 必须是 <body> 的语义反向操作；补偿正确性是作者契约。
 * 3. <compensate> 只允许在一处定义：inline 或顶层 rollback 变更集反向 script，
 * 双定义由 planner 类型化拒绝。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _ScriptChange extends io.nop.db.migration.model.DbChangeModel {
    
    /**
     *  
     * xml name: body
     * 
     */
    private io.nop.core.lang.eval.IEvalAction _body ;
    
    /**
     *  
     * xml name: compensate
     * 
     */
    private io.nop.core.lang.eval.IEvalAction _compensate ;
    
    /**
     *  
     * xml name: dryRun
     * dry-run 执行策略，缺省 skip：skip= dry-run 下不执行（plan 可报告）；
     * execute= dry-run 下执行并注入 isDryRun=true
     */
    private io.nop.db.migration.ScriptDryRun _dryRun ;
    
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
    
    public io.nop.core.lang.eval.IEvalAction getBody(){
      return _body;
    }

    
    public void setBody(io.nop.core.lang.eval.IEvalAction value){
        checkAllowChange();
        
        this._body = value;
           
    }

    
    /**
     * 
     * xml name: compensate
     *  
     */
    
    public io.nop.core.lang.eval.IEvalAction getCompensate(){
      return _compensate;
    }

    
    public void setCompensate(io.nop.core.lang.eval.IEvalAction value){
        checkAllowChange();
        
        this._compensate = value;
           
    }

    
    /**
     * 
     * xml name: dryRun
     *  dry-run 执行策略，缺省 skip：skip= dry-run 下不执行（plan 可报告）；
     * execute= dry-run 下执行并注入 isDryRun=true
     */
    
    public io.nop.db.migration.ScriptDryRun getDryRun(){
      return _dryRun;
    }

    
    public void setDryRun(io.nop.db.migration.ScriptDryRun value){
        checkAllowChange();
        
        this._dryRun = value;
           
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
        out.putNotNull("compensate",this.getCompensate());
        out.putNotNull("dryRun",this.getDryRun());
        out.putNotNull("id",this.getId());
        out.putNotNull("type",this.getType());
    }

    public ScriptChange cloneInstance(){
        ScriptChange instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(ScriptChange instance){
        super.copyTo(instance);
        
        instance.setBody(this.getBody());
        instance.setCompensate(this.getCompensate());
        instance.setDryRun(this.getDryRun());
        instance.setId(this.getId());
        instance.setType(this.getType());
    }

    protected ScriptChange newInstance(){
        return (ScriptChange) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
