package io.nop.stream.flow.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.stream.flow.model.StreamCepModel;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/stream/stream.xdef <p>
 * WI8 DSL v2：单 pattern（patternRef，向后兼容）或多 pattern 多输出
 * （pattern 子声明，每个 pattern 经 as= 输出独立命名流——共享上游链，
 * 不复制 source/keyBy 链；stream-dsl-design §3.3）。两种形态互斥
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _StreamCepModel extends io.nop.stream.flow.model.StreamTransformModel {
    
    /**
     *  
     * xml name: patternRef
     * 
     */
    private java.lang.String _patternRef ;
    
    /**
     *  
     * xml name: patterns
     * 
     */
    private KeyedList<io.nop.stream.flow.model.StreamCepPatternModel> _patterns = KeyedList.emptyList();
    
    /**
     *  
     * xml name: 
     * 
     */
    private java.lang.String _type ;
    
    /**
     * 
     * xml name: patternRef
     *  
     */
    
    public java.lang.String getPatternRef(){
      return _patternRef;
    }

    
    public void setPatternRef(java.lang.String value){
        checkAllowChange();
        
        this._patternRef = value;
           
    }

    
    /**
     * 
     * xml name: patterns
     *  
     */
    
    public java.util.List<io.nop.stream.flow.model.StreamCepPatternModel> getPatterns(){
      return _patterns;
    }

    
    public void setPatterns(java.util.List<io.nop.stream.flow.model.StreamCepPatternModel> value){
        checkAllowChange();
        
        this._patterns = KeyedList.fromList(value, io.nop.stream.flow.model.StreamCepPatternModel::getName);
           
    }

    
    public io.nop.stream.flow.model.StreamCepPatternModel getPattern(String name){
        return this._patterns.getByKey(name);
    }

    public boolean hasPattern(String name){
        return this._patterns.containsKey(name);
    }

    public void addPattern(io.nop.stream.flow.model.StreamCepPatternModel item) {
        checkAllowChange();
        java.util.List<io.nop.stream.flow.model.StreamCepPatternModel> list = this.getPatterns();
        if (list == null || list.isEmpty()) {
            list = new KeyedList<>(io.nop.stream.flow.model.StreamCepPatternModel::getName);
            setPatterns(list);
        }
        list.add(item);
    }
    
    public java.util.Set<String> keySet_patterns(){
        return this._patterns.keySet();
    }

    public boolean hasPatterns(){
        return !this._patterns.isEmpty();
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
        
           this._patterns = io.nop.api.core.util.FreezeHelper.deepFreeze(this._patterns);
            
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("patternRef",this.getPatternRef());
        out.putNotNull("patterns",this.getPatterns());
        out.putNotNull("type",this.getType());
    }

    public StreamCepModel cloneInstance(){
        StreamCepModel instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(StreamCepModel instance){
        super.copyTo(instance);
        
        instance.setPatternRef(this.getPatternRef());
        instance.setPatterns(this.getPatterns());
        instance.setType(this.getType());
    }

    protected StreamCepModel newInstance(){
        return (StreamCepModel) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
