package io.nop.fsm.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.fsm.model.StateTransitionModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/biz/state-machine.xdef <p>
 * XPL域选用规则（本模型统一约定）：
 * - xpl-predicate：布尔守卫表达式，无参数，从IEvalScope读状态机变量。编译到IEvalPredicate
 * （FilterBeanExpressionCompiler），可降级为结构化filter bean，保持守卫可分析/可翻译。用于 when。
 * - xpl：无值动作（语句序列），编译到IEvalAction。用于 invoke、on-entry、on-exit。
 * - xpl-fn:(参数)=>返回类型：带签名函数，编译到IEvalFunction，按声明签名注入实参。
 * 用于 handle-error、invoke-action、message-type-getter 等需要参数的回调。
 * 不要把三者混用：守卫统一为xpl-fn会失去谓词的结构化编译路径；无参动作写xpl-fn是纯仪式。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _StateTransitionModel extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: actions
     * 迁移到目标状态之后执行的action的列表
     */
    private java.util.Set<java.lang.String> _actions ;
    
    /**
     *  
     * xml name: description
     * 
     */
    private java.lang.String _description ;
    
    /**
     *  
     * xml name: event
     * 事件的名称。规定了如下特殊的名称：always表示自动触发，不需要收到事件。 *表示任意事件都导致触发。
     * event类型为任意字符串（非标识符域）：它是运行时的匹配值而非delta键，且经常由message-type-getter
     * 根据外部消息类型动态拼接（如 'send_' + msg.type），来源命名习惯不可控。业务事件命名建议统一采用
     * 模块前缀_动作风格（如 card_overdue、card_chargeoff），下划线是var-name中唯一合法的分隔符，
     * 这样transition按 <event>_<target> 规范化命名id时风格保持一致。
     * 孤儿事件（没有任何外部触发点会发出的事件）的检查属于语义校验，由StateMachineValidator等运行时
     * 校验器负责，不在schema层约束。
     */
    private java.lang.String _event ;
    
    /**
     *  
     * xml name: id
     * 迁移的标识符，必填，无缺省值。必须显式设置且在状态机内全局唯一，delta定制和工具链均按id定位迁移。
     * 因此同一个状态中存在多条相同event的迁移（guard守卫分流）时，每一条都必须有不同的id。
     * id类型为var-name：Java标识符字符集去掉$，即以字母或下划线开头（中文等Unicode字母亦可），
     * 后续为字母/数字/下划线；不支持-、.、/等分隔符。命名建议 <event>_<target>（snake_case）或业务语义camelCase，
     * 与state的id采用同一字符集规则。
     */
    private java.lang.String _id ;
    
    /**
     *  
     * xml name: in
     * 判断当前状态是否为指定状态。格式符合xstate的约定，例如 in="#closed"。 #表示从根路径开始
     */
    private java.lang.String _in ;
    
    /**
     *  
     * xml name: internal
     * 
     */
    private boolean _internal  = false;
    
    /**
     *  
     * xml name: invoke
     * 在迁移到目标状态之前执行
     */
    private io.nop.core.lang.eval.IEvalAction _invoke ;
    
    /**
     *  
     * xml name: target
     * 迁移到的目标状态。如果internal为true，则表示迁移到内部状态，不会触发entry/exit。如果target为空，则表示保持当前状态只触发监听器
     * target直接写目标状态的全局id（状态id在整个状态机内唯一），不支持../或#等相对路径形式。
     */
    private java.lang.String _target ;
    
    /**
     *  
     * xml name: when
     * 
     */
    private io.nop.core.lang.eval.IEvalPredicate _when ;
    
    /**
     * 
     * xml name: actions
     *  迁移到目标状态之后执行的action的列表
     */
    
    public java.util.Set<java.lang.String> getActions(){
      return _actions;
    }

    
    public void setActions(java.util.Set<java.lang.String> value){
        checkAllowChange();
        
        this._actions = value;
           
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
     * xml name: event
     *  事件的名称。规定了如下特殊的名称：always表示自动触发，不需要收到事件。 *表示任意事件都导致触发。
     * event类型为任意字符串（非标识符域）：它是运行时的匹配值而非delta键，且经常由message-type-getter
     * 根据外部消息类型动态拼接（如 'send_' + msg.type），来源命名习惯不可控。业务事件命名建议统一采用
     * 模块前缀_动作风格（如 card_overdue、card_chargeoff），下划线是var-name中唯一合法的分隔符，
     * 这样transition按 <event>_<target> 规范化命名id时风格保持一致。
     * 孤儿事件（没有任何外部触发点会发出的事件）的检查属于语义校验，由StateMachineValidator等运行时
     * 校验器负责，不在schema层约束。
     */
    
    public java.lang.String getEvent(){
      return _event;
    }

    
    public void setEvent(java.lang.String value){
        checkAllowChange();
        
        this._event = value;
           
    }

    
    /**
     * 
     * xml name: id
     *  迁移的标识符，必填，无缺省值。必须显式设置且在状态机内全局唯一，delta定制和工具链均按id定位迁移。
     * 因此同一个状态中存在多条相同event的迁移（guard守卫分流）时，每一条都必须有不同的id。
     * id类型为var-name：Java标识符字符集去掉$，即以字母或下划线开头（中文等Unicode字母亦可），
     * 后续为字母/数字/下划线；不支持-、.、/等分隔符。命名建议 <event>_<target>（snake_case）或业务语义camelCase，
     * 与state的id采用同一字符集规则。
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
     * xml name: in
     *  判断当前状态是否为指定状态。格式符合xstate的约定，例如 in="#closed"。 #表示从根路径开始
     */
    
    public java.lang.String getIn(){
      return _in;
    }

    
    public void setIn(java.lang.String value){
        checkAllowChange();
        
        this._in = value;
           
    }

    
    /**
     * 
     * xml name: internal
     *  
     */
    
    public boolean isInternal(){
      return _internal;
    }

    
    public void setInternal(boolean value){
        checkAllowChange();
        
        this._internal = value;
           
    }

    
    /**
     * 
     * xml name: invoke
     *  在迁移到目标状态之前执行
     */
    
    public io.nop.core.lang.eval.IEvalAction getInvoke(){
      return _invoke;
    }

    
    public void setInvoke(io.nop.core.lang.eval.IEvalAction value){
        checkAllowChange();
        
        this._invoke = value;
           
    }

    
    /**
     * 
     * xml name: target
     *  迁移到的目标状态。如果internal为true，则表示迁移到内部状态，不会触发entry/exit。如果target为空，则表示保持当前状态只触发监听器
     * target直接写目标状态的全局id（状态id在整个状态机内唯一），不支持../或#等相对路径形式。
     */
    
    public java.lang.String getTarget(){
      return _target;
    }

    
    public void setTarget(java.lang.String value){
        checkAllowChange();
        
        this._target = value;
           
    }

    
    /**
     * 
     * xml name: when
     *  
     */
    
    public io.nop.core.lang.eval.IEvalPredicate getWhen(){
      return _when;
    }

    
    public void setWhen(io.nop.core.lang.eval.IEvalPredicate value){
        checkAllowChange();
        
        this._when = value;
           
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
        
        out.putNotNull("actions",this.getActions());
        out.putNotNull("description",this.getDescription());
        out.putNotNull("event",this.getEvent());
        out.putNotNull("id",this.getId());
        out.putNotNull("in",this.getIn());
        out.putNotNull("internal",this.isInternal());
        out.putNotNull("invoke",this.getInvoke());
        out.putNotNull("target",this.getTarget());
        out.putNotNull("when",this.getWhen());
    }

    public StateTransitionModel cloneInstance(){
        StateTransitionModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(StateTransitionModel instance){
        super.copyTo(instance);
        
        instance.setActions(this.getActions());
        instance.setDescription(this.getDescription());
        instance.setEvent(this.getEvent());
        instance.setId(this.getId());
        instance.setIn(this.getIn());
        instance.setInternal(this.isInternal());
        instance.setInvoke(this.getInvoke());
        instance.setTarget(this.getTarget());
        instance.setWhen(this.getWhen());
    }

    protected StateTransitionModel newInstance(){
        return (StateTransitionModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
