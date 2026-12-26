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

import io.nop.ai.dao.entity.NopAiUserAccount;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  用户后端账号绑定: nop_ai_user_account
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopAiUserAccount extends DynamicOrmEntity{
    
    /* 主键: id VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* 用户ID: user_id VARCHAR */
    public static final String PROP_NAME_userId = "userId";
    public static final int PROP_ID_userId = 2;
    
    /* Provider: provider VARCHAR */
    public static final String PROP_NAME_provider = "provider";
    public static final int PROP_ID_provider = 3;
    
    /* 模型类: model_class VARCHAR */
    public static final String PROP_NAME_modelClass = "modelClass";
    public static final int PROP_ID_modelClass = 4;
    
    /* 模型名: model VARCHAR */
    public static final String PROP_NAME_model = "model";
    public static final int PROP_ID_model = 5;
    
    /* 账号Key: account_key VARCHAR */
    public static final String PROP_NAME_accountKey = "accountKey";
    public static final int PROP_ID_accountKey = 6;
    
    /* 账号BaseUrl: account_base_url VARCHAR */
    public static final String PROP_NAME_accountBaseUrl = "accountBaseUrl";
    public static final int PROP_ID_accountBaseUrl = 7;
    
    /* 优先级: priority INTEGER */
    public static final String PROP_NAME_priority = "priority";
    public static final int PROP_ID_priority = 8;
    
    /* 启用: enabled BOOLEAN */
    public static final String PROP_NAME_enabled = "enabled";
    public static final int PROP_ID_enabled = 9;
    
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
    

    private static int _PROP_ID_BOUND = 15;

    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[15];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_userId] = PROP_NAME_userId;
          PROP_NAME_TO_ID.put(PROP_NAME_userId, PROP_ID_userId);
      
          PROP_ID_TO_NAME[PROP_ID_provider] = PROP_NAME_provider;
          PROP_NAME_TO_ID.put(PROP_NAME_provider, PROP_ID_provider);
      
          PROP_ID_TO_NAME[PROP_ID_modelClass] = PROP_NAME_modelClass;
          PROP_NAME_TO_ID.put(PROP_NAME_modelClass, PROP_ID_modelClass);
      
          PROP_ID_TO_NAME[PROP_ID_model] = PROP_NAME_model;
          PROP_NAME_TO_ID.put(PROP_NAME_model, PROP_ID_model);
      
          PROP_ID_TO_NAME[PROP_ID_accountKey] = PROP_NAME_accountKey;
          PROP_NAME_TO_ID.put(PROP_NAME_accountKey, PROP_ID_accountKey);
      
          PROP_ID_TO_NAME[PROP_ID_accountBaseUrl] = PROP_NAME_accountBaseUrl;
          PROP_NAME_TO_ID.put(PROP_NAME_accountBaseUrl, PROP_ID_accountBaseUrl);
      
          PROP_ID_TO_NAME[PROP_ID_priority] = PROP_NAME_priority;
          PROP_NAME_TO_ID.put(PROP_NAME_priority, PROP_ID_priority);
      
          PROP_ID_TO_NAME[PROP_ID_enabled] = PROP_NAME_enabled;
          PROP_NAME_TO_ID.put(PROP_NAME_enabled, PROP_ID_enabled);
      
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
      
    }

    
    /* 主键: id */
    private java.lang.String _id;
    
    /* 用户ID: user_id */
    private java.lang.String _userId;
    
    /* Provider: provider */
    private java.lang.String _provider;
    
    /* 模型类: model_class */
    private java.lang.String _modelClass;
    
    /* 模型名: model */
    private java.lang.String _model;
    
    /* 账号Key: account_key */
    private java.lang.String _accountKey;
    
    /* 账号BaseUrl: account_base_url */
    private java.lang.String _accountBaseUrl;
    
    /* 优先级: priority */
    private java.lang.Integer _priority;
    
    /* 启用: enabled */
    private java.lang.Boolean _enabled;
    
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
    

    public _NopAiUserAccount(){
        // for debug
    }

    protected NopAiUserAccount newInstance(){
        NopAiUserAccount entity = new NopAiUserAccount();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopAiUserAccount cloneInstance() {
        NopAiUserAccount entity = newInstance();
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
      return "io.nop.ai.dao.entity.NopAiUserAccount";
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
        
            case PROP_ID_provider:
               return getProvider();
        
            case PROP_ID_modelClass:
               return getModelClass();
        
            case PROP_ID_model:
               return getModel();
        
            case PROP_ID_accountKey:
               return getAccountKey();
        
            case PROP_ID_accountBaseUrl:
               return getAccountBaseUrl();
        
            case PROP_ID_priority:
               return getPriority();
        
            case PROP_ID_enabled:
               return getEnabled();
        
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
        
            case PROP_ID_provider:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_provider));
               }
               setProvider(typedValue);
               break;
            }
        
            case PROP_ID_modelClass:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_modelClass));
               }
               setModelClass(typedValue);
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
        
            case PROP_ID_accountKey:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_accountKey));
               }
               setAccountKey(typedValue);
               break;
            }
        
            case PROP_ID_accountBaseUrl:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_accountBaseUrl));
               }
               setAccountBaseUrl(typedValue);
               break;
            }
        
            case PROP_ID_priority:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_priority));
               }
               setPriority(typedValue);
               break;
            }
        
            case PROP_ID_enabled:{
               java.lang.Boolean typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toBoolean(value,
                       err-> newTypeConversionError(PROP_NAME_enabled));
               }
               setEnabled(typedValue);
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
        
            case PROP_ID_provider:{
               onInitProp(propId);
               this._provider = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_modelClass:{
               onInitProp(propId);
               this._modelClass = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_model:{
               onInitProp(propId);
               this._model = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_accountKey:{
               onInitProp(propId);
               this._accountKey = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_accountBaseUrl:{
               onInitProp(propId);
               this._accountBaseUrl = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_priority:{
               onInitProp(propId);
               this._priority = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_enabled:{
               onInitProp(propId);
               this._enabled = (java.lang.Boolean)value;
               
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
     * Provider: provider
     */
    public final java.lang.String getProvider(){
         onPropGet(PROP_ID_provider);
         return _provider;
    }

    /**
     * Provider: provider
     */
    public final void setProvider(java.lang.String value){
        if(onPropSet(PROP_ID_provider,value)){
            this._provider = value;
            internalClearRefs(PROP_ID_provider);
            
        }
    }
    
    /**
     * 模型类: model_class
     */
    public final java.lang.String getModelClass(){
         onPropGet(PROP_ID_modelClass);
         return _modelClass;
    }

    /**
     * 模型类: model_class
     */
    public final void setModelClass(java.lang.String value){
        if(onPropSet(PROP_ID_modelClass,value)){
            this._modelClass = value;
            internalClearRefs(PROP_ID_modelClass);
            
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
     * 账号Key: account_key
     */
    public final java.lang.String getAccountKey(){
         onPropGet(PROP_ID_accountKey);
         return _accountKey;
    }

    /**
     * 账号Key: account_key
     */
    public final void setAccountKey(java.lang.String value){
        if(onPropSet(PROP_ID_accountKey,value)){
            this._accountKey = value;
            internalClearRefs(PROP_ID_accountKey);
            
        }
    }
    
    /**
     * 账号BaseUrl: account_base_url
     */
    public final java.lang.String getAccountBaseUrl(){
         onPropGet(PROP_ID_accountBaseUrl);
         return _accountBaseUrl;
    }

    /**
     * 账号BaseUrl: account_base_url
     */
    public final void setAccountBaseUrl(java.lang.String value){
        if(onPropSet(PROP_ID_accountBaseUrl,value)){
            this._accountBaseUrl = value;
            internalClearRefs(PROP_ID_accountBaseUrl);
            
        }
    }
    
    /**
     * 优先级: priority
     */
    public final java.lang.Integer getPriority(){
         onPropGet(PROP_ID_priority);
         return _priority;
    }

    /**
     * 优先级: priority
     */
    public final void setPriority(java.lang.Integer value){
        if(onPropSet(PROP_ID_priority,value)){
            this._priority = value;
            internalClearRefs(PROP_ID_priority);
            
        }
    }
    
    /**
     * 启用: enabled
     */
    public final java.lang.Boolean getEnabled(){
         onPropGet(PROP_ID_enabled);
         return _enabled;
    }

    /**
     * 启用: enabled
     */
    public final void setEnabled(java.lang.Boolean value){
        if(onPropSet(PROP_ID_enabled,value)){
            this._enabled = value;
            internalClearRefs(PROP_ID_enabled);
            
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
    
}
// resume CPD analysis - CPD-ON
