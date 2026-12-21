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

import io.nop.code.dao.entity.NopCodeSymbolAlias;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  符号身份别名: nop_code_symbol_alias
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopCodeSymbolAlias extends DynamicOrmEntity{
    
    /* 主键: ID VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* 索引ID: INDEX_ID VARCHAR */
    public static final String PROP_NAME_indexId = "indexId";
    public static final int PROP_ID_indexId = 2;
    
    /* 旧键: OLD_KEY VARCHAR */
    public static final String PROP_NAME_oldKey = "oldKey";
    public static final int PROP_ID_oldKey = 3;
    
    /* 新键: NEW_KEY VARCHAR */
    public static final String PROP_NAME_newKey = "newKey";
    public static final int PROP_ID_newKey = 4;
    
    /* 原因: REASON VARCHAR */
    public static final String PROP_NAME_reason = "reason";
    public static final int PROP_ID_reason = 5;
    
    /* 状态: STATUS VARCHAR */
    public static final String PROP_NAME_status = "status";
    public static final int PROP_ID_status = 6;
    
    /* 旧符号ID: OLD_SYMBOL_ID VARCHAR */
    public static final String PROP_NAME_oldSymbolId = "oldSymbolId";
    public static final int PROP_ID_oldSymbolId = 7;
    
    /* 新符号ID: NEW_SYMBOL_ID VARCHAR */
    public static final String PROP_NAME_newSymbolId = "newSymbolId";
    public static final int PROP_ID_newSymbolId = 8;
    
    /* 创建时间: CREATED_AT DATETIME */
    public static final String PROP_NAME_createdAt = "createdAt";
    public static final int PROP_ID_createdAt = 9;
    
    /* 生效时间: VALID_FROM DATETIME */
    public static final String PROP_NAME_validFrom = "validFrom";
    public static final int PROP_ID_validFrom = 10;
    
    /* 失效时间: VALID_TO DATETIME */
    public static final String PROP_NAME_validTo = "validTo";
    public static final int PROP_ID_validTo = 11;
    
    /* 删除时间: DELETED_AT DATETIME */
    public static final String PROP_NAME_deletedAt = "deletedAt";
    public static final int PROP_ID_deletedAt = 12;
    
    /* 删除原因: DELETE_REASON VARCHAR */
    public static final String PROP_NAME_deleteReason = "deleteReason";
    public static final int PROP_ID_deleteReason = 13;
    

    private static int _PROP_ID_BOUND = 14;

    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[14];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_indexId] = PROP_NAME_indexId;
          PROP_NAME_TO_ID.put(PROP_NAME_indexId, PROP_ID_indexId);
      
          PROP_ID_TO_NAME[PROP_ID_oldKey] = PROP_NAME_oldKey;
          PROP_NAME_TO_ID.put(PROP_NAME_oldKey, PROP_ID_oldKey);
      
          PROP_ID_TO_NAME[PROP_ID_newKey] = PROP_NAME_newKey;
          PROP_NAME_TO_ID.put(PROP_NAME_newKey, PROP_ID_newKey);
      
          PROP_ID_TO_NAME[PROP_ID_reason] = PROP_NAME_reason;
          PROP_NAME_TO_ID.put(PROP_NAME_reason, PROP_ID_reason);
      
          PROP_ID_TO_NAME[PROP_ID_status] = PROP_NAME_status;
          PROP_NAME_TO_ID.put(PROP_NAME_status, PROP_ID_status);
      
          PROP_ID_TO_NAME[PROP_ID_oldSymbolId] = PROP_NAME_oldSymbolId;
          PROP_NAME_TO_ID.put(PROP_NAME_oldSymbolId, PROP_ID_oldSymbolId);
      
          PROP_ID_TO_NAME[PROP_ID_newSymbolId] = PROP_NAME_newSymbolId;
          PROP_NAME_TO_ID.put(PROP_NAME_newSymbolId, PROP_ID_newSymbolId);
      
          PROP_ID_TO_NAME[PROP_ID_createdAt] = PROP_NAME_createdAt;
          PROP_NAME_TO_ID.put(PROP_NAME_createdAt, PROP_ID_createdAt);
      
          PROP_ID_TO_NAME[PROP_ID_validFrom] = PROP_NAME_validFrom;
          PROP_NAME_TO_ID.put(PROP_NAME_validFrom, PROP_ID_validFrom);
      
          PROP_ID_TO_NAME[PROP_ID_validTo] = PROP_NAME_validTo;
          PROP_NAME_TO_ID.put(PROP_NAME_validTo, PROP_ID_validTo);
      
          PROP_ID_TO_NAME[PROP_ID_deletedAt] = PROP_NAME_deletedAt;
          PROP_NAME_TO_ID.put(PROP_NAME_deletedAt, PROP_ID_deletedAt);
      
          PROP_ID_TO_NAME[PROP_ID_deleteReason] = PROP_NAME_deleteReason;
          PROP_NAME_TO_ID.put(PROP_NAME_deleteReason, PROP_ID_deleteReason);
      
    }

    
    /* 主键: ID */
    private java.lang.String _id;
    
    /* 索引ID: INDEX_ID */
    private java.lang.String _indexId;
    
    /* 旧键: OLD_KEY */
    private java.lang.String _oldKey;
    
    /* 新键: NEW_KEY */
    private java.lang.String _newKey;
    
    /* 原因: REASON */
    private java.lang.String _reason;
    
    /* 状态: STATUS */
    private java.lang.String _status;
    
    /* 旧符号ID: OLD_SYMBOL_ID */
    private java.lang.String _oldSymbolId;
    
    /* 新符号ID: NEW_SYMBOL_ID */
    private java.lang.String _newSymbolId;
    
    /* 创建时间: CREATED_AT */
    private java.sql.Timestamp _createdAt;
    
    /* 生效时间: VALID_FROM */
    private java.sql.Timestamp _validFrom;
    
    /* 失效时间: VALID_TO */
    private java.sql.Timestamp _validTo;
    
    /* 删除时间: DELETED_AT */
    private java.sql.Timestamp _deletedAt;
    
    /* 删除原因: DELETE_REASON */
    private java.lang.String _deleteReason;
    

    public _NopCodeSymbolAlias(){
        // for debug
    }

    protected NopCodeSymbolAlias newInstance(){
        NopCodeSymbolAlias entity = new NopCodeSymbolAlias();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopCodeSymbolAlias cloneInstance() {
        NopCodeSymbolAlias entity = newInstance();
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
      return "io.nop.code.dao.entity.NopCodeSymbolAlias";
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
        
            case PROP_ID_oldKey:
               return getOldKey();
        
            case PROP_ID_newKey:
               return getNewKey();
        
            case PROP_ID_reason:
               return getReason();
        
            case PROP_ID_status:
               return getStatus();
        
            case PROP_ID_oldSymbolId:
               return getOldSymbolId();
        
            case PROP_ID_newSymbolId:
               return getNewSymbolId();
        
            case PROP_ID_createdAt:
               return getCreatedAt();
        
            case PROP_ID_validFrom:
               return getValidFrom();
        
            case PROP_ID_validTo:
               return getValidTo();
        
            case PROP_ID_deletedAt:
               return getDeletedAt();
        
            case PROP_ID_deleteReason:
               return getDeleteReason();
        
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
        
            case PROP_ID_oldKey:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_oldKey));
               }
               setOldKey(typedValue);
               break;
            }
        
            case PROP_ID_newKey:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_newKey));
               }
               setNewKey(typedValue);
               break;
            }
        
            case PROP_ID_reason:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_reason));
               }
               setReason(typedValue);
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
        
            case PROP_ID_oldSymbolId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_oldSymbolId));
               }
               setOldSymbolId(typedValue);
               break;
            }
        
            case PROP_ID_newSymbolId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_newSymbolId));
               }
               setNewSymbolId(typedValue);
               break;
            }
        
            case PROP_ID_createdAt:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_createdAt));
               }
               setCreatedAt(typedValue);
               break;
            }
        
            case PROP_ID_validFrom:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_validFrom));
               }
               setValidFrom(typedValue);
               break;
            }
        
            case PROP_ID_validTo:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_validTo));
               }
               setValidTo(typedValue);
               break;
            }
        
            case PROP_ID_deletedAt:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_deletedAt));
               }
               setDeletedAt(typedValue);
               break;
            }
        
            case PROP_ID_deleteReason:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_deleteReason));
               }
               setDeleteReason(typedValue);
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
        
            case PROP_ID_oldKey:{
               onInitProp(propId);
               this._oldKey = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_newKey:{
               onInitProp(propId);
               this._newKey = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_reason:{
               onInitProp(propId);
               this._reason = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_status:{
               onInitProp(propId);
               this._status = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_oldSymbolId:{
               onInitProp(propId);
               this._oldSymbolId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_newSymbolId:{
               onInitProp(propId);
               this._newSymbolId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_createdAt:{
               onInitProp(propId);
               this._createdAt = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_validFrom:{
               onInitProp(propId);
               this._validFrom = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_validTo:{
               onInitProp(propId);
               this._validTo = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_deletedAt:{
               onInitProp(propId);
               this._deletedAt = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_deleteReason:{
               onInitProp(propId);
               this._deleteReason = (java.lang.String)value;
               
               break;
            }
        
           default:
              super.orm_internalSet(propId,value);
        }
    }

    
    /**
     * 主键: ID
     */
    public final java.lang.String getId(){
         onPropGet(PROP_ID_id);
         return _id;
    }

    /**
     * 主键: ID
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
     * 旧键: OLD_KEY
     */
    public final java.lang.String getOldKey(){
         onPropGet(PROP_ID_oldKey);
         return _oldKey;
    }

    /**
     * 旧键: OLD_KEY
     */
    public final void setOldKey(java.lang.String value){
        if(onPropSet(PROP_ID_oldKey,value)){
            this._oldKey = value;
            internalClearRefs(PROP_ID_oldKey);
            
        }
    }
    
    /**
     * 新键: NEW_KEY
     */
    public final java.lang.String getNewKey(){
         onPropGet(PROP_ID_newKey);
         return _newKey;
    }

    /**
     * 新键: NEW_KEY
     */
    public final void setNewKey(java.lang.String value){
        if(onPropSet(PROP_ID_newKey,value)){
            this._newKey = value;
            internalClearRefs(PROP_ID_newKey);
            
        }
    }
    
    /**
     * 原因: REASON
     */
    public final java.lang.String getReason(){
         onPropGet(PROP_ID_reason);
         return _reason;
    }

    /**
     * 原因: REASON
     */
    public final void setReason(java.lang.String value){
        if(onPropSet(PROP_ID_reason,value)){
            this._reason = value;
            internalClearRefs(PROP_ID_reason);
            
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
     * 旧符号ID: OLD_SYMBOL_ID
     */
    public final java.lang.String getOldSymbolId(){
         onPropGet(PROP_ID_oldSymbolId);
         return _oldSymbolId;
    }

    /**
     * 旧符号ID: OLD_SYMBOL_ID
     */
    public final void setOldSymbolId(java.lang.String value){
        if(onPropSet(PROP_ID_oldSymbolId,value)){
            this._oldSymbolId = value;
            internalClearRefs(PROP_ID_oldSymbolId);
            
        }
    }
    
    /**
     * 新符号ID: NEW_SYMBOL_ID
     */
    public final java.lang.String getNewSymbolId(){
         onPropGet(PROP_ID_newSymbolId);
         return _newSymbolId;
    }

    /**
     * 新符号ID: NEW_SYMBOL_ID
     */
    public final void setNewSymbolId(java.lang.String value){
        if(onPropSet(PROP_ID_newSymbolId,value)){
            this._newSymbolId = value;
            internalClearRefs(PROP_ID_newSymbolId);
            
        }
    }
    
    /**
     * 创建时间: CREATED_AT
     */
    public final java.sql.Timestamp getCreatedAt(){
         onPropGet(PROP_ID_createdAt);
         return _createdAt;
    }

    /**
     * 创建时间: CREATED_AT
     */
    public final void setCreatedAt(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_createdAt,value)){
            this._createdAt = value;
            internalClearRefs(PROP_ID_createdAt);
            
        }
    }
    
    /**
     * 生效时间: VALID_FROM
     */
    public final java.sql.Timestamp getValidFrom(){
         onPropGet(PROP_ID_validFrom);
         return _validFrom;
    }

    /**
     * 生效时间: VALID_FROM
     */
    public final void setValidFrom(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_validFrom,value)){
            this._validFrom = value;
            internalClearRefs(PROP_ID_validFrom);
            
        }
    }
    
    /**
     * 失效时间: VALID_TO
     */
    public final java.sql.Timestamp getValidTo(){
         onPropGet(PROP_ID_validTo);
         return _validTo;
    }

    /**
     * 失效时间: VALID_TO
     */
    public final void setValidTo(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_validTo,value)){
            this._validTo = value;
            internalClearRefs(PROP_ID_validTo);
            
        }
    }
    
    /**
     * 删除时间: DELETED_AT
     */
    public final java.sql.Timestamp getDeletedAt(){
         onPropGet(PROP_ID_deletedAt);
         return _deletedAt;
    }

    /**
     * 删除时间: DELETED_AT
     */
    public final void setDeletedAt(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_deletedAt,value)){
            this._deletedAt = value;
            internalClearRefs(PROP_ID_deletedAt);
            
        }
    }
    
    /**
     * 删除原因: DELETE_REASON
     */
    public final java.lang.String getDeleteReason(){
         onPropGet(PROP_ID_deleteReason);
         return _deleteReason;
    }

    /**
     * 删除原因: DELETE_REASON
     */
    public final void setDeleteReason(java.lang.String value){
        if(onPropSet(PROP_ID_deleteReason,value)){
            this._deleteReason = value;
            internalClearRefs(PROP_ID_deleteReason);
            
        }
    }
    
}
// resume CPD analysis - CPD-ON
