package io.nop.fsm.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.fsm.model.StateModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/biz/state-machine.xdef <p>
 * 
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _StateModel extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: activities
     * 进入state时启动activity，离开state时停止activity
     */
    private java.util.Set<java.lang.String> _activities ;
    
    /**
     *  
     * xml name: description
     * 
     */
    private java.lang.String _description ;
    
    /**
     *  
     * xml name: displayName
     * 
     */
    private java.lang.String _displayName ;
    
    /**
     *  
     * xml name: entry
     * 进入本状态时执行的action的列表
     */
    private java.util.Set<java.lang.String> _entry ;
    
    /**
     *  
     * xml name: exit
     * 退出本状态时执行的action的列表
     */
    private java.util.Set<java.lang.String> _exit ;
    
    /**
     *  
     * xml name: final
     * 是否为结束状态。如果是，则进入此状态会导致子状态机退出。
     */
    private boolean _final  = false;
    
    /**
     *  
     * xml name: handle-error
     * 状态迁移出现异常时触发的监听函数。如果返回true，则认为异常已经被处理，不对外抛出异常
     */
    private io.nop.core.lang.eval.IEvalFunction _handleError ;
    
    /**
     *  
     * xml name: id
     * 为了简化设计，状态的id在整个状态机内部唯一，即子状态的id也不能和父状态id重复。
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: initial
     * 当状态为复合状态，具有嵌套结构时，initial指定初始进入的子状态的id
     */
    private java.lang.String _initial ;
    
    /**
     *  
     * xml name: meta
     * invariant 登记面约定（WI16 钉死）：meta 保留键 "invariants" 约定为状态/状态机级
     * 不变量声明容器（xjson-map 内数组字段，逐条含 id/description 与断言表达式）。
     * 本 schema 不新增 invariant 子元素（零结构变更）；fsm 运行时不消费 meta.invariants，
     * 其消费方为证明工具链（kms semantics 封闭键扩展，后续 WI）与人工审计。
     */
    private java.util.Map<java.lang.String,java.lang.Object> _meta ;
    
    /**
     *  
     * xml name: onDone
     * 子状态机成功执行完毕后会触发跳转，这里指定跳转到的目标状态
     */
    private java.lang.String _onDone ;
    
    /**
     *  
     * xml name: on-entry
     * 进入状态时触发的监听函数
     */
    private io.nop.core.lang.eval.IEvalAction _onEntry ;
    
    /**
     *  
     * xml name: onError
     * 子状态执过程中出现异常时，父状态机可以捕获异常，跳转到指定状态
     */
    private java.lang.String _onError ;
    
    /**
     *  
     * xml name: on-exit
     * 离开状态时触发的监听函数
     */
    private io.nop.core.lang.eval.IEvalAction _onExit ;
    
    /**
     *  
     * xml name: stateValue
     * state的id为字符串形式，但是保存到数据库中的实体状态字段可能是整数值，通过stateValue可以指定对应的保存到数据库中的值。
     */
    private java.lang.Object _stateValue ;
    
    /**
     *  
     * xml name: state
     * 子状态
     */
    private KeyedList<io.nop.fsm.model.StateModel> _states = KeyedList.emptyList();
    
    /**
     *  
     * xml name: transition
     * XPL域选用规则（本模型统一约定）：
     * - xpl-predicate：布尔守卫表达式，无参数，从IEvalScope读状态机变量。编译到IEvalPredicate
     * （FilterBeanExpressionCompiler），可降级为结构化filter bean，保持守卫可分析/可翻译。用于 when。
     * - xpl：无值动作（语句序列），编译到IEvalAction。用于 invoke、on-entry、on-exit。
     * - xpl-fn:(参数)=>返回类型：带签名函数，编译到IEvalFunction，按声明签名注入实参。
     * 用于 handle-error、invoke-action、message-type-getter 等需要参数的回调。
     * 不要把三者混用：守卫统一为xpl-fn会失去谓词的结构化编译路径；无参动作写xpl-fn是纯仪式。
     */
    private KeyedList<io.nop.fsm.model.StateTransitionModel> _transitions = KeyedList.emptyList();
    
    /**
     * 
     * xml name: activities
     *  进入state时启动activity，离开state时停止activity
     */
    
    public java.util.Set<java.lang.String> getActivities(){
      return _activities;
    }

    
    public void setActivities(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._activities = value;
           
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
     * xml name: displayName
     *  
     */
    
    public java.lang.String getDisplayName(){
      return _displayName;
    }

    
    public void setDisplayName(java.lang.String value){
        checkAllowChange();
        
        this._displayName = value;
           
    }

    
    /**
     * 
     * xml name: entry
     *  进入本状态时执行的action的列表
     */
    
    public java.util.Set<java.lang.String> getEntry(){
      return _entry;
    }

    
    public void setEntry(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._entry = value;
           
    }

    
    /**
     * 
     * xml name: exit
     *  退出本状态时执行的action的列表
     */
    
    public java.util.Set<java.lang.String> getExit(){
      return _exit;
    }

    
    public void setExit(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._exit = value;
           
    }

    
    /**
     * 
     * xml name: final
     *  是否为结束状态。如果是，则进入此状态会导致子状态机退出。
     */
    
    public boolean isFinal(){
      return _final;
    }

    
    public void setFinal(boolean value){
        checkAllowChange();
        
        this._final = value;
           
    }

    
    /**
     * 
     * xml name: handle-error
     *  状态迁移出现异常时触发的监听函数。如果返回true，则认为异常已经被处理，不对外抛出异常
     */
    
    public io.nop.core.lang.eval.IEvalFunction getHandleError(){
      return _handleError;
    }

    
    public void setHandleError(io.nop.core.lang.eval.IEvalFunction value){
        checkAllowChange();
        
        this._handleError = value;
           
    }

    
    /**
     * 
     * xml name: id
     *  为了简化设计，状态的id在整个状态机内部唯一，即子状态的id也不能和父状态id重复。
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
     * xml name: initial
     *  当状态为复合状态，具有嵌套结构时，initial指定初始进入的子状态的id
     */
    
    public java.lang.String getInitial(){
      return _initial;
    }

    
    public void setInitial(java.lang.String value){
        checkAllowChange();
        
        this._initial = value;
           
    }

    
    /**
     * 
     * xml name: meta
     *  invariant 登记面约定（WI16 钉死）：meta 保留键 "invariants" 约定为状态/状态机级
     * 不变量声明容器（xjson-map 内数组字段，逐条含 id/description 与断言表达式）。
     * 本 schema 不新增 invariant 子元素（零结构变更）；fsm 运行时不消费 meta.invariants，
     * 其消费方为证明工具链（kms semantics 封闭键扩展，后续 WI）与人工审计。
     */
    
    public java.util.Map<java.lang.String,java.lang.Object> getMeta(){
      return _meta;
    }

    
    public void setMeta(java.util.Map<java.lang.String,java.lang.Object> value){
        checkAllowChange();
        
        this._meta = value;
           
    }

    
    public boolean hasMeta(){
        return this._meta != null && !this._meta.isEmpty();
    }
    
    /**
     * 
     * xml name: onDone
     *  子状态机成功执行完毕后会触发跳转，这里指定跳转到的目标状态
     */
    
    public java.lang.String getOnDone(){
      return _onDone;
    }

    
    public void setOnDone(java.lang.String value){
        checkAllowChange();
        
        this._onDone = value;
           
    }

    
    /**
     * 
     * xml name: on-entry
     *  进入状态时触发的监听函数
     */
    
    public io.nop.core.lang.eval.IEvalAction getOnEntry(){
      return _onEntry;
    }

    
    public void setOnEntry(io.nop.core.lang.eval.IEvalAction value){
        checkAllowChange();
        
        this._onEntry = value;
           
    }

    
    /**
     * 
     * xml name: onError
     *  子状态执过程中出现异常时，父状态机可以捕获异常，跳转到指定状态
     */
    
    public java.lang.String getOnError(){
      return _onError;
    }

    
    public void setOnError(java.lang.String value){
        checkAllowChange();
        
        this._onError = value;
           
    }

    
    /**
     * 
     * xml name: on-exit
     *  离开状态时触发的监听函数
     */
    
    public io.nop.core.lang.eval.IEvalAction getOnExit(){
      return _onExit;
    }

    
    public void setOnExit(io.nop.core.lang.eval.IEvalAction value){
        checkAllowChange();
        
        this._onExit = value;
           
    }

    
    /**
     * 
     * xml name: stateValue
     *  state的id为字符串形式，但是保存到数据库中的实体状态字段可能是整数值，通过stateValue可以指定对应的保存到数据库中的值。
     */
    
    public java.lang.Object getStateValue(){
      return _stateValue;
    }

    
    public void setStateValue(java.lang.Object value){
        checkAllowChange();
        
        this._stateValue = value;
           
    }

    
    /**
     * 
     * xml name: state
     *  子状态
     */
    
    public java.util.List<io.nop.fsm.model.StateModel> getStates(){
      return _states;
    }

    
    public void setStates(java.util.List<io.nop.fsm.model.StateModel> value){
        checkAllowChange();
        
        this._states = KeyedList.fromList(value, io.nop.fsm.model.StateModel::getId);
           
    }

    
    public io.nop.fsm.model.StateModel getState(String name){
        return this._states.getByKey(name);
    }

    public boolean hasState(String name){
        return this._states.containsKey(name);
    }

    public void addState(io.nop.fsm.model.StateModel item) {
        checkAllowChange();
        java.util.List<io.nop.fsm.model.StateModel> list = this.getStates();
        if (list == null || list.isEmpty()) {
            list = new KeyedList<>(io.nop.fsm.model.StateModel::getId);
            setStates(list);
        }
        list.add(item);
    }
    
    public java.util.Set<String> keySet_states(){
        return this._states.keySet();
    }

    public boolean hasStates(){
        return !this._states.isEmpty();
    }
    
    /**
     * 
     * xml name: transition
     *  XPL域选用规则（本模型统一约定）：
     * - xpl-predicate：布尔守卫表达式，无参数，从IEvalScope读状态机变量。编译到IEvalPredicate
     * （FilterBeanExpressionCompiler），可降级为结构化filter bean，保持守卫可分析/可翻译。用于 when。
     * - xpl：无值动作（语句序列），编译到IEvalAction。用于 invoke、on-entry、on-exit。
     * - xpl-fn:(参数)=>返回类型：带签名函数，编译到IEvalFunction，按声明签名注入实参。
     * 用于 handle-error、invoke-action、message-type-getter 等需要参数的回调。
     * 不要把三者混用：守卫统一为xpl-fn会失去谓词的结构化编译路径；无参动作写xpl-fn是纯仪式。
     */
    
    public java.util.List<io.nop.fsm.model.StateTransitionModel> getTransitions(){
      return _transitions;
    }

    
    public void setTransitions(java.util.List<io.nop.fsm.model.StateTransitionModel> value){
        checkAllowChange();
        
        this._transitions = KeyedList.fromList(value, io.nop.fsm.model.StateTransitionModel::getId);
           
    }

    
    public io.nop.fsm.model.StateTransitionModel getTransition(String name){
        return this._transitions.getByKey(name);
    }

    public boolean hasTransition(String name){
        return this._transitions.containsKey(name);
    }

    public void addTransition(io.nop.fsm.model.StateTransitionModel item) {
        checkAllowChange();
        java.util.List<io.nop.fsm.model.StateTransitionModel> list = this.getTransitions();
        if (list == null || list.isEmpty()) {
            list = new KeyedList<>(io.nop.fsm.model.StateTransitionModel::getId);
            setTransitions(list);
        }
        list.add(item);
    }
    
    public java.util.Set<String> keySet_transitions(){
        return this._transitions.keySet();
    }

    public boolean hasTransitions(){
        return !this._transitions.isEmpty();
    }
    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
           this._states = io.nop.api.core.util.FreezeHelper.deepFreeze(this._states);
            
           this._transitions = io.nop.api.core.util.FreezeHelper.deepFreeze(this._transitions);
            
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("activities",this.getActivities());
        out.putNotNull("description",this.getDescription());
        out.putNotNull("displayName",this.getDisplayName());
        out.putNotNull("entry",this.getEntry());
        out.putNotNull("exit",this.getExit());
        out.putNotNull("final",this.isFinal());
        out.putNotNull("handleError",this.getHandleError());
        out.putNotNull("id",this.getId());
        out.putNotNull("initial",this.getInitial());
        out.putNotNull("meta",this.getMeta());
        out.putNotNull("onDone",this.getOnDone());
        out.putNotNull("onEntry",this.getOnEntry());
        out.putNotNull("onError",this.getOnError());
        out.putNotNull("onExit",this.getOnExit());
        out.putNotNull("stateValue",this.getStateValue());
        out.putNotNull("states",this.getStates());
        out.putNotNull("transitions",this.getTransitions());
    }

    public StateModel cloneInstance(){
        StateModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(StateModel instance){
        super.copyTo(instance);
        
        instance.setActivities(this.getActivities());
        instance.setDescription(this.getDescription());
        instance.setDisplayName(this.getDisplayName());
        instance.setEntry(this.getEntry());
        instance.setExit(this.getExit());
        instance.setFinal(this.isFinal());
        instance.setHandleError(this.getHandleError());
        instance.setId(this.getId());
        instance.setInitial(this.getInitial());
        instance.setMeta(this.getMeta());
        instance.setOnDone(this.getOnDone());
        instance.setOnEntry(this.getOnEntry());
        instance.setOnError(this.getOnError());
        instance.setOnExit(this.getOnExit());
        instance.setStateValue(this.getStateValue());
        instance.setStates(this.getStates());
        instance.setTransitions(this.getTransitions());
    }

    protected StateModel newInstance(){
        return (StateModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
