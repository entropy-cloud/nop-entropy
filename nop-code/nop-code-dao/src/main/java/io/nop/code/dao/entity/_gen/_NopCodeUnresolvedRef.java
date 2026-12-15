package io.nop.code.dao.entity._gen;

import io.nop.orm.model.IEntityModel;
import io.nop.orm.support.DynamicOrmEntity;
import io.nop.orm.support.OrmEntitySet; //NOPMD - suppressed UnusedImports - Auto Gen Code
import io.nop.orm.IOrmEntitySet; //NOPMD - suppressed UnusedImports - Auto Gen Code

import io.nop.api.core.convert.ConvertHelper;
import java.util.Map;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;

import io.nop.code.dao.entity.NopCodeUnresolvedRef;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  未解析引用: nop_code_unresolved_ref
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopCodeUnresolvedRef extends DynamicOrmEntity{
    
    /* ID: ID VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* 索引ID: INDEX_ID VARCHAR */
    public static final String PROP_NAME_indexId = "indexId";
    public static final int PROP_ID_indexId = 2;
    
    /* 来源符号ID: FROM_SYMBOL_ID VARCHAR */
    public static final String PROP_NAME_fromSymbolId = "fromSymbolId";
    public static final int PROP_ID_fromSymbolId = 3;
    
    /* 文件ID: FILE_ID VARCHAR */
    public static final String PROP_NAME_fileId = "fileId";
    public static final int PROP_ID_fileId = 4;
    
    /* 引用名称: REFERENCE_NAME VARCHAR */
    public static final String PROP_NAME_referenceName = "referenceName";
    public static final int PROP_ID_referenceName = 5;
    
    /* 引用类型: REFERENCE_KIND VARCHAR */
    public static final String PROP_NAME_referenceKind = "referenceKind";
    public static final int PROP_ID_referenceKind = 6;
    
    /* 行号: LINE INTEGER */
    public static final String PROP_NAME_line = "line";
    public static final int PROP_ID_line = 7;
    
    /* 列号: COLUMN INTEGER */
    public static final String PROP_NAME_column = "column";
    public static final int PROP_ID_column = 8;
    
    /* 候选列表: CANDIDATES VARCHAR */
    public static final String PROP_NAME_candidates = "candidates";
    public static final int PROP_ID_candidates = 9;
    
    /* 状态: STATUS VARCHAR */
    public static final String PROP_NAME_status = "status";
    public static final int PROP_ID_status = 10;
    
    /* 解析目标ID: RESOLVED_TARGET_ID VARCHAR */
    public static final String PROP_NAME_resolvedTargetId = "resolvedTargetId";
    public static final int PROP_ID_resolvedTargetId = 11;
    
    /* 重试次数: ATTEMPT_COUNT INTEGER */
    public static final String PROP_NAME_attemptCount = "attemptCount";
    public static final int PROP_ID_attemptCount = 12;
    
    /* 最后尝试时间: LAST_ATTEMPT_AT DATETIME */
    public static final String PROP_NAME_lastAttemptAt = "lastAttemptAt";
    public static final int PROP_ID_lastAttemptAt = 13;
    

    private static int _PROP_ID_BOUND = 14;

    
    /* relation:  */
    public static final String PROP_NAME_index = "index";
    
    /* relation:  */
    public static final String PROP_NAME_file = "file";
    
    /* component:  */
    public static final String PROP_NAME_candidatesComponent = "candidatesComponent";
    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[14];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_indexId] = PROP_NAME_indexId;
          PROP_NAME_TO_ID.put(PROP_NAME_indexId, PROP_ID_indexId);
      
          PROP_ID_TO_NAME[PROP_ID_fromSymbolId] = PROP_NAME_fromSymbolId;
          PROP_NAME_TO_ID.put(PROP_NAME_fromSymbolId, PROP_ID_fromSymbolId);
      
          PROP_ID_TO_NAME[PROP_ID_fileId] = PROP_NAME_fileId;
          PROP_NAME_TO_ID.put(PROP_NAME_fileId, PROP_ID_fileId);
      
          PROP_ID_TO_NAME[PROP_ID_referenceName] = PROP_NAME_referenceName;
          PROP_NAME_TO_ID.put(PROP_NAME_referenceName, PROP_ID_referenceName);
      
          PROP_ID_TO_NAME[PROP_ID_referenceKind] = PROP_NAME_referenceKind;
          PROP_NAME_TO_ID.put(PROP_NAME_referenceKind, PROP_ID_referenceKind);
      
          PROP_ID_TO_NAME[PROP_ID_line] = PROP_NAME_line;
          PROP_NAME_TO_ID.put(PROP_NAME_line, PROP_ID_line);
      
          PROP_ID_TO_NAME[PROP_ID_column] = PROP_NAME_column;
          PROP_NAME_TO_ID.put(PROP_NAME_column, PROP_ID_column);
      
          PROP_ID_TO_NAME[PROP_ID_candidates] = PROP_NAME_candidates;
          PROP_NAME_TO_ID.put(PROP_NAME_candidates, PROP_ID_candidates);
      
          PROP_ID_TO_NAME[PROP_ID_status] = PROP_NAME_status;
          PROP_NAME_TO_ID.put(PROP_NAME_status, PROP_ID_status);
      
          PROP_ID_TO_NAME[PROP_ID_resolvedTargetId] = PROP_NAME_resolvedTargetId;
          PROP_NAME_TO_ID.put(PROP_NAME_resolvedTargetId, PROP_ID_resolvedTargetId);
      
          PROP_ID_TO_NAME[PROP_ID_attemptCount] = PROP_NAME_attemptCount;
          PROP_NAME_TO_ID.put(PROP_NAME_attemptCount, PROP_ID_attemptCount);
      
          PROP_ID_TO_NAME[PROP_ID_lastAttemptAt] = PROP_NAME_lastAttemptAt;
          PROP_NAME_TO_ID.put(PROP_NAME_lastAttemptAt, PROP_ID_lastAttemptAt);
      
    }

    
    /* ID: ID */
    private java.lang.String _id;
    
    /* 索引ID: INDEX_ID */
    private java.lang.String _indexId;
    
    /* 来源符号ID: FROM_SYMBOL_ID */
    private java.lang.String _fromSymbolId;
    
    /* 文件ID: FILE_ID */
    private java.lang.String _fileId;
    
    /* 引用名称: REFERENCE_NAME */
    private java.lang.String _referenceName;
    
    /* 引用类型: REFERENCE_KIND */
    private java.lang.String _referenceKind;
    
    /* 行号: LINE */
    private java.lang.Integer _line;
    
    /* 列号: COLUMN */
    private java.lang.Integer _column;
    
    /* 候选列表: CANDIDATES */
    private java.lang.String _candidates;
    
    /* 状态: STATUS */
    private java.lang.String _status;
    
    /* 解析目标ID: RESOLVED_TARGET_ID */
    private java.lang.String _resolvedTargetId;
    
    /* 重试次数: ATTEMPT_COUNT */
    private java.lang.Integer _attemptCount;
    
    /* 最后尝试时间: LAST_ATTEMPT_AT */
    private java.sql.Timestamp _lastAttemptAt;
    

    public _NopCodeUnresolvedRef(){
        // for debug
    }

    protected NopCodeUnresolvedRef newInstance(){
        NopCodeUnresolvedRef entity = new NopCodeUnresolvedRef();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopCodeUnresolvedRef cloneInstance() {
        NopCodeUnresolvedRef entity = newInstance();
        orm_forEachInitedProp((value, propId) -> {
            entity.orm_propValue(propId,value);
        });
        return entity;
    }

    @Override
    public String orm_entityName() {
      // 如果存在实体模型对象，则以模型对象上的设置为准
      IEntityModel entityModel = orm_entityModel();
      if(entityModel != null)
          return entityModel.getName();
      return "io.nop.code.dao.entity.NopCodeUnresolvedRef";
    }

    @Override
    public int orm_propIdBound(){
      IEntityModel entityModel = orm_entityModel();
      if(entityModel != null)
          return entityModel.getPropIdBound();
      return _PROP_ID_BOUND;
    }

    @Override
    public Object orm_id() {
    
        return buildSimpleId(PROP_ID_id);
     
    }

    @Override
    public boolean orm_isPrimary(int propId) {
        
            return propId == PROP_ID_id;
          
    }

    @Override
    public String orm_propName(int propId) {
        if(propId >= PROP_ID_TO_NAME.length)
            return super.orm_propName(propId);
        String propName = PROP_ID_TO_NAME[propId];
        if(propName == null)
           return super.orm_propName(propId);
        return propName;
    }

    @Override
    public int orm_propId(String propName) {
        Integer propId = PROP_NAME_TO_ID.get(propName);
        if(propId == null)
            return super.orm_propId(propName);
        return propId;
    }

    @Override
    public Object orm_propValue(int propId) {
        switch(propId){
        
            case PROP_ID_id:
               return getId();
        
            case PROP_ID_indexId:
               return getIndexId();
        
            case PROP_ID_fromSymbolId:
               return getFromSymbolId();
        
            case PROP_ID_fileId:
               return getFileId();
        
            case PROP_ID_referenceName:
               return getReferenceName();
        
            case PROP_ID_referenceKind:
               return getReferenceKind();
        
            case PROP_ID_line:
               return getLine();
        
            case PROP_ID_column:
               return getColumn();
        
            case PROP_ID_candidates:
               return getCandidates();
        
            case PROP_ID_status:
               return getStatus();
        
            case PROP_ID_resolvedTargetId:
               return getResolvedTargetId();
        
            case PROP_ID_attemptCount:
               return getAttemptCount();
        
            case PROP_ID_lastAttemptAt:
               return getLastAttemptAt();
        
           default:
              return super.orm_propValue(propId);
        }
    }

    

    @Override
    public void orm_propValue(int propId, Object value){
        switch(propId){
        
            case PROP_ID_id:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_id));
               }
               setId(typedValue);
               break;
            }
        
            case PROP_ID_indexId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_indexId));
               }
               setIndexId(typedValue);
               break;
            }
        
            case PROP_ID_fromSymbolId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_fromSymbolId));
               }
               setFromSymbolId(typedValue);
               break;
            }
        
            case PROP_ID_fileId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_fileId));
               }
               setFileId(typedValue);
               break;
            }
        
            case PROP_ID_referenceName:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_referenceName));
               }
               setReferenceName(typedValue);
               break;
            }
        
            case PROP_ID_referenceKind:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_referenceKind));
               }
               setReferenceKind(typedValue);
               break;
            }
        
            case PROP_ID_line:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_line));
               }
               setLine(typedValue);
               break;
            }
        
            case PROP_ID_column:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_column));
               }
               setColumn(typedValue);
               break;
            }
        
            case PROP_ID_candidates:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_candidates));
               }
               setCandidates(typedValue);
               break;
            }
        
            case PROP_ID_status:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_status));
               }
               setStatus(typedValue);
               break;
            }
        
            case PROP_ID_resolvedTargetId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_resolvedTargetId));
               }
               setResolvedTargetId(typedValue);
               break;
            }
        
            case PROP_ID_attemptCount:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_attemptCount));
               }
               setAttemptCount(typedValue);
               break;
            }
        
            case PROP_ID_lastAttemptAt:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_lastAttemptAt));
               }
               setLastAttemptAt(typedValue);
               break;
            }
        
           default:
              super.orm_propValue(propId,value);
        }
    }

    @Override
    public void orm_internalSet(int propId, Object value) {
        switch(propId){
        
            case PROP_ID_id:{
               onInitProp(propId);
               this._id = (java.lang.String)value;
               orm_id(); // 如果是设置主键字段，则触发watcher
               break;
            }
        
            case PROP_ID_indexId:{
               onInitProp(propId);
               this._indexId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_fromSymbolId:{
               onInitProp(propId);
               this._fromSymbolId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_fileId:{
               onInitProp(propId);
               this._fileId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_referenceName:{
               onInitProp(propId);
               this._referenceName = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_referenceKind:{
               onInitProp(propId);
               this._referenceKind = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_line:{
               onInitProp(propId);
               this._line = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_column:{
               onInitProp(propId);
               this._column = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_candidates:{
               onInitProp(propId);
               this._candidates = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_status:{
               onInitProp(propId);
               this._status = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_resolvedTargetId:{
               onInitProp(propId);
               this._resolvedTargetId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_attemptCount:{
               onInitProp(propId);
               this._attemptCount = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_lastAttemptAt:{
               onInitProp(propId);
               this._lastAttemptAt = (java.sql.Timestamp)value;
               
               break;
            }
        
           default:
              super.orm_internalSet(propId,value);
        }
    }

    
    /**
     * ID: ID
     */
    public final java.lang.String getId(){
         onPropGet(PROP_ID_id);
         return _id;
    }

    /**
     * ID: ID
     */
    public final void setId(java.lang.String value){
        if(onPropSet(PROP_ID_id,value)){
            this._id = value;
            internalClearRefs(PROP_ID_id);
            orm_id();
        }
    }
    
    /**
     * 索引ID: INDEX_ID
     */
    public final java.lang.String getIndexId(){
         onPropGet(PROP_ID_indexId);
         return _indexId;
    }

    /**
     * 索引ID: INDEX_ID
     */
    public final void setIndexId(java.lang.String value){
        if(onPropSet(PROP_ID_indexId,value)){
            this._indexId = value;
            internalClearRefs(PROP_ID_indexId);
            
        }
    }
    
    /**
     * 来源符号ID: FROM_SYMBOL_ID
     */
    public final java.lang.String getFromSymbolId(){
         onPropGet(PROP_ID_fromSymbolId);
         return _fromSymbolId;
    }

    /**
     * 来源符号ID: FROM_SYMBOL_ID
     */
    public final void setFromSymbolId(java.lang.String value){
        if(onPropSet(PROP_ID_fromSymbolId,value)){
            this._fromSymbolId = value;
            internalClearRefs(PROP_ID_fromSymbolId);
            
        }
    }
    
    /**
     * 文件ID: FILE_ID
     */
    public final java.lang.String getFileId(){
         onPropGet(PROP_ID_fileId);
         return _fileId;
    }

    /**
     * 文件ID: FILE_ID
     */
    public final void setFileId(java.lang.String value){
        if(onPropSet(PROP_ID_fileId,value)){
            this._fileId = value;
            internalClearRefs(PROP_ID_fileId);
            
        }
    }
    
    /**
     * 引用名称: REFERENCE_NAME
     */
    public final java.lang.String getReferenceName(){
         onPropGet(PROP_ID_referenceName);
         return _referenceName;
    }

    /**
     * 引用名称: REFERENCE_NAME
     */
    public final void setReferenceName(java.lang.String value){
        if(onPropSet(PROP_ID_referenceName,value)){
            this._referenceName = value;
            internalClearRefs(PROP_ID_referenceName);
            
        }
    }
    
    /**
     * 引用类型: REFERENCE_KIND
     */
    public final java.lang.String getReferenceKind(){
         onPropGet(PROP_ID_referenceKind);
         return _referenceKind;
    }

    /**
     * 引用类型: REFERENCE_KIND
     */
    public final void setReferenceKind(java.lang.String value){
        if(onPropSet(PROP_ID_referenceKind,value)){
            this._referenceKind = value;
            internalClearRefs(PROP_ID_referenceKind);
            
        }
    }
    
    /**
     * 行号: LINE
     */
    public final java.lang.Integer getLine(){
         onPropGet(PROP_ID_line);
         return _line;
    }

    /**
     * 行号: LINE
     */
    public final void setLine(java.lang.Integer value){
        if(onPropSet(PROP_ID_line,value)){
            this._line = value;
            internalClearRefs(PROP_ID_line);
            
        }
    }
    
    /**
     * 列号: COLUMN
     */
    public final java.lang.Integer getColumn(){
         onPropGet(PROP_ID_column);
         return _column;
    }

    /**
     * 列号: COLUMN
     */
    public final void setColumn(java.lang.Integer value){
        if(onPropSet(PROP_ID_column,value)){
            this._column = value;
            internalClearRefs(PROP_ID_column);
            
        }
    }
    
    /**
     * 候选列表: CANDIDATES
     */
    public final java.lang.String getCandidates(){
         onPropGet(PROP_ID_candidates);
         return _candidates;
    }

    /**
     * 候选列表: CANDIDATES
     */
    public final void setCandidates(java.lang.String value){
        if(onPropSet(PROP_ID_candidates,value)){
            this._candidates = value;
            internalClearRefs(PROP_ID_candidates);
            
        }
    }
    
    /**
     * 状态: STATUS
     */
    public final java.lang.String getStatus(){
         onPropGet(PROP_ID_status);
         return _status;
    }

    /**
     * 状态: STATUS
     */
    public final void setStatus(java.lang.String value){
        if(onPropSet(PROP_ID_status,value)){
            this._status = value;
            internalClearRefs(PROP_ID_status);
            
        }
    }
    
    /**
     * 解析目标ID: RESOLVED_TARGET_ID
     */
    public final java.lang.String getResolvedTargetId(){
         onPropGet(PROP_ID_resolvedTargetId);
         return _resolvedTargetId;
    }

    /**
     * 解析目标ID: RESOLVED_TARGET_ID
     */
    public final void setResolvedTargetId(java.lang.String value){
        if(onPropSet(PROP_ID_resolvedTargetId,value)){
            this._resolvedTargetId = value;
            internalClearRefs(PROP_ID_resolvedTargetId);
            
        }
    }
    
    /**
     * 重试次数: ATTEMPT_COUNT
     */
    public final java.lang.Integer getAttemptCount(){
         onPropGet(PROP_ID_attemptCount);
         return _attemptCount;
    }

    /**
     * 重试次数: ATTEMPT_COUNT
     */
    public final void setAttemptCount(java.lang.Integer value){
        if(onPropSet(PROP_ID_attemptCount,value)){
            this._attemptCount = value;
            internalClearRefs(PROP_ID_attemptCount);
            
        }
    }
    
    /**
     * 最后尝试时间: LAST_ATTEMPT_AT
     */
    public final java.sql.Timestamp getLastAttemptAt(){
         onPropGet(PROP_ID_lastAttemptAt);
         return _lastAttemptAt;
    }

    /**
     * 最后尝试时间: LAST_ATTEMPT_AT
     */
    public final void setLastAttemptAt(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_lastAttemptAt,value)){
            this._lastAttemptAt = value;
            internalClearRefs(PROP_ID_lastAttemptAt);
            
        }
    }
    
    /**
     * 
     */
    public final io.nop.code.dao.entity.NopCodeIndex getIndex(){
       return (io.nop.code.dao.entity.NopCodeIndex)internalGetRefEntity(PROP_NAME_index);
    }

    public final void setIndex(io.nop.code.dao.entity.NopCodeIndex refEntity){
   
           if(refEntity == null){
           
                   this.setIndexId(null);
               
           }else{
           internalSetRefEntity(PROP_NAME_index, refEntity,()->{
           
                           this.setIndexId(refEntity.getId());
                       
           });
           }
       
    }
       
    /**
     * 
     */
    public final io.nop.code.dao.entity.NopCodeFile getFile(){
       return (io.nop.code.dao.entity.NopCodeFile)internalGetRefEntity(PROP_NAME_file);
    }

    public final void setFile(io.nop.code.dao.entity.NopCodeFile refEntity){
   
           if(refEntity == null){
           
                   this.setFileId(null);
               
           }else{
           internalSetRefEntity(PROP_NAME_file, refEntity,()->{
           
                           this.setFileId(refEntity.getId());
                       
           });
           }
       
    }
       
   private io.nop.orm.component.JsonOrmComponent _candidatesComponent;

   private static Map<String,Integer> COMPONENT_PROP_ID_MAP_candidatesComponent = new HashMap<>();
   static{
      
         COMPONENT_PROP_ID_MAP_candidatesComponent.put(io.nop.orm.component.JsonOrmComponent.PROP_NAME__jsonText,PROP_ID_candidates);
      
   }

   public final io.nop.orm.component.JsonOrmComponent getCandidatesComponent(){
      if(_candidatesComponent == null){
          _candidatesComponent = new io.nop.orm.component.JsonOrmComponent();
          _candidatesComponent.bindToEntity(this, COMPONENT_PROP_ID_MAP_candidatesComponent);
      }
      return _candidatesComponent;
   }

}
// resume CPD analysis - CPD-ON
