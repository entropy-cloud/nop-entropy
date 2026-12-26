package io.nop.ai.dao.entity._gen;

import io.nop.orm.model.IEntityModel;
import io.nop.orm.support.DynamicOrmEntity;
import io.nop.orm.support.OrmEntitySet; //NOPMD - suppressed UnusedImports - Auto Gen Code
import io.nop.orm.IOrmEntitySet; //NOPMD - suppressed UnusedImports - Auto Gen Code

import io.nop.api.core.convert.ConvertHelper;
import java.util.Map;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;

import io.nop.ai.dao.entity.NopAiUsageAggregate;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  AI用量聚合: nop_ai_usage_aggregate
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopAiUsageAggregate extends DynamicOrmEntity{
    
    /* 主键: id VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* 用户ID: user_id VARCHAR */
    public static final String PROP_NAME_userId = "userId";
    public static final int PROP_ID_userId = 2;
    
    /* 账号键: account_key VARCHAR */
    public static final String PROP_NAME_accountKey = "accountKey";
    public static final int PROP_ID_accountKey = 3;
    
    /* 模型名: model VARCHAR */
    public static final String PROP_NAME_model = "model";
    public static final int PROP_ID_model = 4;
    
    /* 窗口起始: window_start TIMESTAMP */
    public static final String PROP_NAME_windowStart = "windowStart";
    public static final int PROP_ID_windowStart = 5;
    
    /* Prompt Tokens: prompt_tokens BIGINT */
    public static final String PROP_NAME_promptTokens = "promptTokens";
    public static final int PROP_ID_promptTokens = 6;
    
    /* Completion Tokens: completion_tokens BIGINT */
    public static final String PROP_NAME_completionTokens = "completionTokens";
    public static final int PROP_ID_completionTokens = 7;
    
    /* Total Tokens: total_tokens BIGINT */
    public static final String PROP_NAME_totalTokens = "totalTokens";
    public static final int PROP_ID_totalTokens = 8;
    
    /* 请求次数: request_count BIGINT */
    public static final String PROP_NAME_requestCount = "requestCount";
    public static final int PROP_ID_requestCount = 9;
    
    /* 数据版本: version INTEGER */
    public static final String PROP_NAME_version = "version";
    public static final int PROP_ID_version = 10;
    
    /* 创建人: created_by VARCHAR */
    public static final String PROP_NAME_createdBy = "createdBy";
    public static final int PROP_ID_createdBy = 11;
    
    /* 创建时间: create_time TIMESTAMP */
    public static final String PROP_NAME_createTime = "createTime";
    public static final int PROP_ID_createTime = 12;
    
    /* 修改人: updated_by VARCHAR */
    public static final String PROP_NAME_updatedBy = "updatedBy";
    public static final int PROP_ID_updatedBy = 13;
    
    /* 修改时间: update_time TIMESTAMP */
    public static final String PROP_NAME_updateTime = "updateTime";
    public static final int PROP_ID_updateTime = 14;
    
    /* Cost Credit: cost_credit BIGINT */
    public static final String PROP_NAME_costCredit = "costCredit";
    public static final int PROP_ID_costCredit = 15;
    

    private static int _PROP_ID_BOUND = 16;

    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[16];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_userId] = PROP_NAME_userId;
          PROP_NAME_TO_ID.put(PROP_NAME_userId, PROP_ID_userId);
      
          PROP_ID_TO_NAME[PROP_ID_accountKey] = PROP_NAME_accountKey;
          PROP_NAME_TO_ID.put(PROP_NAME_accountKey, PROP_ID_accountKey);
      
          PROP_ID_TO_NAME[PROP_ID_model] = PROP_NAME_model;
          PROP_NAME_TO_ID.put(PROP_NAME_model, PROP_ID_model);
      
          PROP_ID_TO_NAME[PROP_ID_windowStart] = PROP_NAME_windowStart;
          PROP_NAME_TO_ID.put(PROP_NAME_windowStart, PROP_ID_windowStart);
      
          PROP_ID_TO_NAME[PROP_ID_promptTokens] = PROP_NAME_promptTokens;
          PROP_NAME_TO_ID.put(PROP_NAME_promptTokens, PROP_ID_promptTokens);
      
          PROP_ID_TO_NAME[PROP_ID_completionTokens] = PROP_NAME_completionTokens;
          PROP_NAME_TO_ID.put(PROP_NAME_completionTokens, PROP_ID_completionTokens);
      
          PROP_ID_TO_NAME[PROP_ID_totalTokens] = PROP_NAME_totalTokens;
          PROP_NAME_TO_ID.put(PROP_NAME_totalTokens, PROP_ID_totalTokens);
      
          PROP_ID_TO_NAME[PROP_ID_requestCount] = PROP_NAME_requestCount;
          PROP_NAME_TO_ID.put(PROP_NAME_requestCount, PROP_ID_requestCount);
      
          PROP_ID_TO_NAME[PROP_ID_version] = PROP_NAME_version;
          PROP_NAME_TO_ID.put(PROP_NAME_version, PROP_ID_version);
      
          PROP_ID_TO_NAME[PROP_ID_createdBy] = PROP_NAME_createdBy;
          PROP_NAME_TO_ID.put(PROP_NAME_createdBy, PROP_ID_createdBy);
      
          PROP_ID_TO_NAME[PROP_ID_createTime] = PROP_NAME_createTime;
          PROP_NAME_TO_ID.put(PROP_NAME_createTime, PROP_ID_createTime);
      
          PROP_ID_TO_NAME[PROP_ID_updatedBy] = PROP_NAME_updatedBy;
          PROP_NAME_TO_ID.put(PROP_NAME_updatedBy, PROP_ID_updatedBy);
      
          PROP_ID_TO_NAME[PROP_ID_updateTime] = PROP_NAME_updateTime;
          PROP_NAME_TO_ID.put(PROP_NAME_updateTime, PROP_ID_updateTime);
      
          PROP_ID_TO_NAME[PROP_ID_costCredit] = PROP_NAME_costCredit;
          PROP_NAME_TO_ID.put(PROP_NAME_costCredit, PROP_ID_costCredit);
      
    }

    
    /* 主键: id */
    private java.lang.String _id;
    
    /* 用户ID: user_id */
    private java.lang.String _userId;
    
    /* 账号键: account_key */
    private java.lang.String _accountKey;
    
    /* 模型名: model */
    private java.lang.String _model;
    
    /* 窗口起始: window_start */
    private java.sql.Timestamp _windowStart;
    
    /* Prompt Tokens: prompt_tokens */
    private java.lang.Long _promptTokens;
    
    /* Completion Tokens: completion_tokens */
    private java.lang.Long _completionTokens;
    
    /* Total Tokens: total_tokens */
    private java.lang.Long _totalTokens;
    
    /* 请求次数: request_count */
    private java.lang.Long _requestCount;
    
    /* 数据版本: version */
    private java.lang.Integer _version;
    
    /* 创建人: created_by */
    private java.lang.String _createdBy;
    
    /* 创建时间: create_time */
    private java.sql.Timestamp _createTime;
    
    /* 修改人: updated_by */
    private java.lang.String _updatedBy;
    
    /* 修改时间: update_time */
    private java.sql.Timestamp _updateTime;
    
    /* Cost Credit: cost_credit */
    private java.lang.Long _costCredit;
    

    public _NopAiUsageAggregate(){
        // for debug
    }

    protected NopAiUsageAggregate newInstance(){
        NopAiUsageAggregate entity = new NopAiUsageAggregate();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopAiUsageAggregate cloneInstance() {
        NopAiUsageAggregate entity = newInstance();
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
      return "io.nop.ai.dao.entity.NopAiUsageAggregate";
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
        
            case PROP_ID_userId:
               return getUserId();
        
            case PROP_ID_accountKey:
               return getAccountKey();
        
            case PROP_ID_model:
               return getModel();
        
            case PROP_ID_windowStart:
               return getWindowStart();
        
            case PROP_ID_promptTokens:
               return getPromptTokens();
        
            case PROP_ID_completionTokens:
               return getCompletionTokens();
        
            case PROP_ID_totalTokens:
               return getTotalTokens();
        
            case PROP_ID_requestCount:
               return getRequestCount();
        
            case PROP_ID_version:
               return getVersion();
        
            case PROP_ID_createdBy:
               return getCreatedBy();
        
            case PROP_ID_createTime:
               return getCreateTime();
        
            case PROP_ID_updatedBy:
               return getUpdatedBy();
        
            case PROP_ID_updateTime:
               return getUpdateTime();
        
            case PROP_ID_costCredit:
               return getCostCredit();
        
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
        
            case PROP_ID_userId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_userId));
               }
               setUserId(typedValue);
               break;
            }
        
            case PROP_ID_accountKey:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_accountKey));
               }
               setAccountKey(typedValue);
               break;
            }
        
            case PROP_ID_model:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_model));
               }
               setModel(typedValue);
               break;
            }
        
            case PROP_ID_windowStart:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_windowStart));
               }
               setWindowStart(typedValue);
               break;
            }
        
            case PROP_ID_promptTokens:{
               java.lang.Long typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLong(value,
                       err-> newTypeConversionError(PROP_NAME_promptTokens));
               }
               setPromptTokens(typedValue);
               break;
            }
        
            case PROP_ID_completionTokens:{
               java.lang.Long typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLong(value,
                       err-> newTypeConversionError(PROP_NAME_completionTokens));
               }
               setCompletionTokens(typedValue);
               break;
            }
        
            case PROP_ID_totalTokens:{
               java.lang.Long typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLong(value,
                       err-> newTypeConversionError(PROP_NAME_totalTokens));
               }
               setTotalTokens(typedValue);
               break;
            }
        
            case PROP_ID_requestCount:{
               java.lang.Long typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLong(value,
                       err-> newTypeConversionError(PROP_NAME_requestCount));
               }
               setRequestCount(typedValue);
               break;
            }
        
            case PROP_ID_version:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_version));
               }
               setVersion(typedValue);
               break;
            }
        
            case PROP_ID_createdBy:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_createdBy));
               }
               setCreatedBy(typedValue);
               break;
            }
        
            case PROP_ID_createTime:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_createTime));
               }
               setCreateTime(typedValue);
               break;
            }
        
            case PROP_ID_updatedBy:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_updatedBy));
               }
               setUpdatedBy(typedValue);
               break;
            }
        
            case PROP_ID_updateTime:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_updateTime));
               }
               setUpdateTime(typedValue);
               break;
            }
        
            case PROP_ID_costCredit:{
               java.lang.Long typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLong(value,
                       err-> newTypeConversionError(PROP_NAME_costCredit));
               }
               setCostCredit(typedValue);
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
        
            case PROP_ID_userId:{
               onInitProp(propId);
               this._userId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_accountKey:{
               onInitProp(propId);
               this._accountKey = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_model:{
               onInitProp(propId);
               this._model = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_windowStart:{
               onInitProp(propId);
               this._windowStart = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_promptTokens:{
               onInitProp(propId);
               this._promptTokens = (java.lang.Long)value;
               
               break;
            }
        
            case PROP_ID_completionTokens:{
               onInitProp(propId);
               this._completionTokens = (java.lang.Long)value;
               
               break;
            }
        
            case PROP_ID_totalTokens:{
               onInitProp(propId);
               this._totalTokens = (java.lang.Long)value;
               
               break;
            }
        
            case PROP_ID_requestCount:{
               onInitProp(propId);
               this._requestCount = (java.lang.Long)value;
               
               break;
            }
        
            case PROP_ID_version:{
               onInitProp(propId);
               this._version = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_createdBy:{
               onInitProp(propId);
               this._createdBy = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_createTime:{
               onInitProp(propId);
               this._createTime = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_updatedBy:{
               onInitProp(propId);
               this._updatedBy = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_updateTime:{
               onInitProp(propId);
               this._updateTime = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_costCredit:{
               onInitProp(propId);
               this._costCredit = (java.lang.Long)value;
               
               break;
            }
        
           default:
              super.orm_internalSet(propId,value);
        }
    }

    
    /**
     * 主键: id
     */
    public final java.lang.String getId(){
         onPropGet(PROP_ID_id);
         return _id;
    }

    /**
     * 主键: id
     */
    public final void setId(java.lang.String value){
        if(onPropSet(PROP_ID_id,value)){
            this._id = value;
            internalClearRefs(PROP_ID_id);
            orm_id();
        }
    }
    
    /**
     * 用户ID: user_id
     */
    public final java.lang.String getUserId(){
         onPropGet(PROP_ID_userId);
         return _userId;
    }

    /**
     * 用户ID: user_id
     */
    public final void setUserId(java.lang.String value){
        if(onPropSet(PROP_ID_userId,value)){
            this._userId = value;
            internalClearRefs(PROP_ID_userId);
            
        }
    }
    
    /**
     * 账号键: account_key
     */
    public final java.lang.String getAccountKey(){
         onPropGet(PROP_ID_accountKey);
         return _accountKey;
    }

    /**
     * 账号键: account_key
     */
    public final void setAccountKey(java.lang.String value){
        if(onPropSet(PROP_ID_accountKey,value)){
            this._accountKey = value;
            internalClearRefs(PROP_ID_accountKey);
            
        }
    }
    
    /**
     * 模型名: model
     */
    public final java.lang.String getModel(){
         onPropGet(PROP_ID_model);
         return _model;
    }

    /**
     * 模型名: model
     */
    public final void setModel(java.lang.String value){
        if(onPropSet(PROP_ID_model,value)){
            this._model = value;
            internalClearRefs(PROP_ID_model);
            
        }
    }
    
    /**
     * 窗口起始: window_start
     */
    public final java.sql.Timestamp getWindowStart(){
         onPropGet(PROP_ID_windowStart);
         return _windowStart;
    }

    /**
     * 窗口起始: window_start
     */
    public final void setWindowStart(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_windowStart,value)){
            this._windowStart = value;
            internalClearRefs(PROP_ID_windowStart);
            
        }
    }
    
    /**
     * Prompt Tokens: prompt_tokens
     */
    public final java.lang.Long getPromptTokens(){
         onPropGet(PROP_ID_promptTokens);
         return _promptTokens;
    }

    /**
     * Prompt Tokens: prompt_tokens
     */
    public final void setPromptTokens(java.lang.Long value){
        if(onPropSet(PROP_ID_promptTokens,value)){
            this._promptTokens = value;
            internalClearRefs(PROP_ID_promptTokens);
            
        }
    }
    
    /**
     * Completion Tokens: completion_tokens
     */
    public final java.lang.Long getCompletionTokens(){
         onPropGet(PROP_ID_completionTokens);
         return _completionTokens;
    }

    /**
     * Completion Tokens: completion_tokens
     */
    public final void setCompletionTokens(java.lang.Long value){
        if(onPropSet(PROP_ID_completionTokens,value)){
            this._completionTokens = value;
            internalClearRefs(PROP_ID_completionTokens);
            
        }
    }
    
    /**
     * Total Tokens: total_tokens
     */
    public final java.lang.Long getTotalTokens(){
         onPropGet(PROP_ID_totalTokens);
         return _totalTokens;
    }

    /**
     * Total Tokens: total_tokens
     */
    public final void setTotalTokens(java.lang.Long value){
        if(onPropSet(PROP_ID_totalTokens,value)){
            this._totalTokens = value;
            internalClearRefs(PROP_ID_totalTokens);
            
        }
    }
    
    /**
     * 请求次数: request_count
     */
    public final java.lang.Long getRequestCount(){
         onPropGet(PROP_ID_requestCount);
         return _requestCount;
    }

    /**
     * 请求次数: request_count
     */
    public final void setRequestCount(java.lang.Long value){
        if(onPropSet(PROP_ID_requestCount,value)){
            this._requestCount = value;
            internalClearRefs(PROP_ID_requestCount);
            
        }
    }
    
    /**
     * 数据版本: version
     */
    public final java.lang.Integer getVersion(){
         onPropGet(PROP_ID_version);
         return _version;
    }

    /**
     * 数据版本: version
     */
    public final void setVersion(java.lang.Integer value){
        if(onPropSet(PROP_ID_version,value)){
            this._version = value;
            internalClearRefs(PROP_ID_version);
            
        }
    }
    
    /**
     * 创建人: created_by
     */
    public final java.lang.String getCreatedBy(){
         onPropGet(PROP_ID_createdBy);
         return _createdBy;
    }

    /**
     * 创建人: created_by
     */
    public final void setCreatedBy(java.lang.String value){
        if(onPropSet(PROP_ID_createdBy,value)){
            this._createdBy = value;
            internalClearRefs(PROP_ID_createdBy);
            
        }
    }
    
    /**
     * 创建时间: create_time
     */
    public final java.sql.Timestamp getCreateTime(){
         onPropGet(PROP_ID_createTime);
         return _createTime;
    }

    /**
     * 创建时间: create_time
     */
    public final void setCreateTime(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_createTime,value)){
            this._createTime = value;
            internalClearRefs(PROP_ID_createTime);
            
        }
    }
    
    /**
     * 修改人: updated_by
     */
    public final java.lang.String getUpdatedBy(){
         onPropGet(PROP_ID_updatedBy);
         return _updatedBy;
    }

    /**
     * 修改人: updated_by
     */
    public final void setUpdatedBy(java.lang.String value){
        if(onPropSet(PROP_ID_updatedBy,value)){
            this._updatedBy = value;
            internalClearRefs(PROP_ID_updatedBy);
            
        }
    }
    
    /**
     * 修改时间: update_time
     */
    public final java.sql.Timestamp getUpdateTime(){
         onPropGet(PROP_ID_updateTime);
         return _updateTime;
    }

    /**
     * 修改时间: update_time
     */
    public final void setUpdateTime(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_updateTime,value)){
            this._updateTime = value;
            internalClearRefs(PROP_ID_updateTime);
            
        }
    }
    
    /**
     * Cost Credit: cost_credit
     */
    public final java.lang.Long getCostCredit(){
         onPropGet(PROP_ID_costCredit);
         return _costCredit;
    }

    /**
     * Cost Credit: cost_credit
     */
    public final void setCostCredit(java.lang.Long value){
        if(onPropSet(PROP_ID_costCredit,value)){
            this._costCredit = value;
            internalClearRefs(PROP_ID_costCredit);
            
        }
    }
    
}
// resume CPD analysis - CPD-ON
