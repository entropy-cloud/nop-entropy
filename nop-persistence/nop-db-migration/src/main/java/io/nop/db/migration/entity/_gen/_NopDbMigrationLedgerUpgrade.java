package io.nop.db.migration.entity._gen;

import io.nop.orm.model.IEntityModel;
import io.nop.orm.support.DynamicOrmEntity;
import io.nop.orm.support.OrmEntitySet; //NOPMD - suppressed UnusedImports - Auto Gen Code
import io.nop.orm.IOrmEntitySet; //NOPMD - suppressed UnusedImports - Auto Gen Code

import io.nop.api.core.convert.ConvertHelper;
import java.util.Map;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;

import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  Migration Ledger Upgrade: nop_db_migration_ledger_upgrade
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopDbMigrationLedgerUpgrade extends DynamicOrmEntity{
    
    /* Upgrade ID: ID VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* Stage: STAGE VARCHAR */
    public static final String PROP_NAME_stage = "stage";
    public static final int PROP_ID_stage = 2;
    
    /* Source Table Name: SOURCE_TABLE_NAME VARCHAR */
    public static final String PROP_NAME_sourceTableName = "sourceTableName";
    public static final int PROP_ID_sourceTableName = 3;
    
    /* Source Shape: SOURCE_SHAPE VARCHAR */
    public static final String PROP_NAME_sourceShape = "sourceShape";
    public static final int PROP_ID_sourceShape = 4;
    
    /* Started On: STARTED_ON TIMESTAMP */
    public static final String PROP_NAME_startedOn = "startedOn";
    public static final int PROP_ID_startedOn = 5;
    
    /* Updated On: UPDATED_ON TIMESTAMP */
    public static final String PROP_NAME_updatedOn = "updatedOn";
    public static final int PROP_ID_updatedOn = 6;
    
    /* Source Row Count: SOURCE_ROW_COUNT INTEGER */
    public static final String PROP_NAME_sourceRowCount = "sourceRowCount";
    public static final int PROP_ID_sourceRowCount = 7;
    
    /* Mapped Row Count: MAPPED_ROW_COUNT INTEGER */
    public static final String PROP_NAME_mappedRowCount = "mappedRowCount";
    public static final int PROP_ID_mappedRowCount = 8;
    
    /* Detail: DETAIL CLOB */
    public static final String PROP_NAME_detail = "detail";
    public static final int PROP_ID_detail = 9;
    

    private static int _PROP_ID_BOUND = 10;

    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[10];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_stage] = PROP_NAME_stage;
          PROP_NAME_TO_ID.put(PROP_NAME_stage, PROP_ID_stage);
      
          PROP_ID_TO_NAME[PROP_ID_sourceTableName] = PROP_NAME_sourceTableName;
          PROP_NAME_TO_ID.put(PROP_NAME_sourceTableName, PROP_ID_sourceTableName);
      
          PROP_ID_TO_NAME[PROP_ID_sourceShape] = PROP_NAME_sourceShape;
          PROP_NAME_TO_ID.put(PROP_NAME_sourceShape, PROP_ID_sourceShape);
      
          PROP_ID_TO_NAME[PROP_ID_startedOn] = PROP_NAME_startedOn;
          PROP_NAME_TO_ID.put(PROP_NAME_startedOn, PROP_ID_startedOn);
      
          PROP_ID_TO_NAME[PROP_ID_updatedOn] = PROP_NAME_updatedOn;
          PROP_NAME_TO_ID.put(PROP_NAME_updatedOn, PROP_ID_updatedOn);
      
          PROP_ID_TO_NAME[PROP_ID_sourceRowCount] = PROP_NAME_sourceRowCount;
          PROP_NAME_TO_ID.put(PROP_NAME_sourceRowCount, PROP_ID_sourceRowCount);
      
          PROP_ID_TO_NAME[PROP_ID_mappedRowCount] = PROP_NAME_mappedRowCount;
          PROP_NAME_TO_ID.put(PROP_NAME_mappedRowCount, PROP_ID_mappedRowCount);
      
          PROP_ID_TO_NAME[PROP_ID_detail] = PROP_NAME_detail;
          PROP_NAME_TO_ID.put(PROP_NAME_detail, PROP_ID_detail);
      
    }

    
    /* Upgrade ID: ID */
    private java.lang.String _id;
    
    /* Stage: STAGE */
    private java.lang.String _stage;
    
    /* Source Table Name: SOURCE_TABLE_NAME */
    private java.lang.String _sourceTableName;
    
    /* Source Shape: SOURCE_SHAPE */
    private java.lang.String _sourceShape;
    
    /* Started On: STARTED_ON */
    private java.time.LocalDateTime _startedOn;
    
    /* Updated On: UPDATED_ON */
    private java.time.LocalDateTime _updatedOn;
    
    /* Source Row Count: SOURCE_ROW_COUNT */
    private java.lang.Integer _sourceRowCount;
    
    /* Mapped Row Count: MAPPED_ROW_COUNT */
    private java.lang.Integer _mappedRowCount;
    
    /* Detail: DETAIL */
    private java.lang.String _detail;
    

    public _NopDbMigrationLedgerUpgrade(){
        // for debug
    }

    protected NopDbMigrationLedgerUpgrade newInstance(){
        NopDbMigrationLedgerUpgrade entity = new NopDbMigrationLedgerUpgrade();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopDbMigrationLedgerUpgrade cloneInstance() {
        NopDbMigrationLedgerUpgrade entity = newInstance();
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
      return "io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade";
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
        
            case PROP_ID_stage:
               return getStage();
        
            case PROP_ID_sourceTableName:
               return getSourceTableName();
        
            case PROP_ID_sourceShape:
               return getSourceShape();
        
            case PROP_ID_startedOn:
               return getStartedOn();
        
            case PROP_ID_updatedOn:
               return getUpdatedOn();
        
            case PROP_ID_sourceRowCount:
               return getSourceRowCount();
        
            case PROP_ID_mappedRowCount:
               return getMappedRowCount();
        
            case PROP_ID_detail:
               return getDetail();
        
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
        
            case PROP_ID_stage:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_stage));
               }
               setStage(typedValue);
               break;
            }
        
            case PROP_ID_sourceTableName:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_sourceTableName));
               }
               setSourceTableName(typedValue);
               break;
            }
        
            case PROP_ID_sourceShape:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_sourceShape));
               }
               setSourceShape(typedValue);
               break;
            }
        
            case PROP_ID_startedOn:{
               java.time.LocalDateTime typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLocalDateTime(value,
                       err-> newTypeConversionError(PROP_NAME_startedOn));
               }
               setStartedOn(typedValue);
               break;
            }
        
            case PROP_ID_updatedOn:{
               java.time.LocalDateTime typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLocalDateTime(value,
                       err-> newTypeConversionError(PROP_NAME_updatedOn));
               }
               setUpdatedOn(typedValue);
               break;
            }
        
            case PROP_ID_sourceRowCount:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_sourceRowCount));
               }
               setSourceRowCount(typedValue);
               break;
            }
        
            case PROP_ID_mappedRowCount:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_mappedRowCount));
               }
               setMappedRowCount(typedValue);
               break;
            }
        
            case PROP_ID_detail:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_detail));
               }
               setDetail(typedValue);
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
        
            case PROP_ID_stage:{
               onInitProp(propId);
               this._stage = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_sourceTableName:{
               onInitProp(propId);
               this._sourceTableName = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_sourceShape:{
               onInitProp(propId);
               this._sourceShape = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_startedOn:{
               onInitProp(propId);
               this._startedOn = (java.time.LocalDateTime)value;
               
               break;
            }
        
            case PROP_ID_updatedOn:{
               onInitProp(propId);
               this._updatedOn = (java.time.LocalDateTime)value;
               
               break;
            }
        
            case PROP_ID_sourceRowCount:{
               onInitProp(propId);
               this._sourceRowCount = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_mappedRowCount:{
               onInitProp(propId);
               this._mappedRowCount = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_detail:{
               onInitProp(propId);
               this._detail = (java.lang.String)value;
               
               break;
            }
        
           default:
              super.orm_internalSet(propId,value);
        }
    }

    
    /**
     * Upgrade ID: ID
     */
    public final java.lang.String getId(){
         onPropGet(PROP_ID_id);
         return _id;
    }

    /**
     * Upgrade ID: ID
     */
    public final void setId(java.lang.String value){
        if(onPropSet(PROP_ID_id,value)){
            this._id = value;
            internalClearRefs(PROP_ID_id);
            orm_id();
        }
    }
    
    /**
     * Stage: STAGE
     */
    public final java.lang.String getStage(){
         onPropGet(PROP_ID_stage);
         return _stage;
    }

    /**
     * Stage: STAGE
     */
    public final void setStage(java.lang.String value){
        if(onPropSet(PROP_ID_stage,value)){
            this._stage = value;
            internalClearRefs(PROP_ID_stage);
            
        }
    }
    
    /**
     * Source Table Name: SOURCE_TABLE_NAME
     */
    public final java.lang.String getSourceTableName(){
         onPropGet(PROP_ID_sourceTableName);
         return _sourceTableName;
    }

    /**
     * Source Table Name: SOURCE_TABLE_NAME
     */
    public final void setSourceTableName(java.lang.String value){
        if(onPropSet(PROP_ID_sourceTableName,value)){
            this._sourceTableName = value;
            internalClearRefs(PROP_ID_sourceTableName);
            
        }
    }
    
    /**
     * Source Shape: SOURCE_SHAPE
     */
    public final java.lang.String getSourceShape(){
         onPropGet(PROP_ID_sourceShape);
         return _sourceShape;
    }

    /**
     * Source Shape: SOURCE_SHAPE
     */
    public final void setSourceShape(java.lang.String value){
        if(onPropSet(PROP_ID_sourceShape,value)){
            this._sourceShape = value;
            internalClearRefs(PROP_ID_sourceShape);
            
        }
    }
    
    /**
     * Started On: STARTED_ON
     */
    public final java.time.LocalDateTime getStartedOn(){
         onPropGet(PROP_ID_startedOn);
         return _startedOn;
    }

    /**
     * Started On: STARTED_ON
     */
    public final void setStartedOn(java.time.LocalDateTime value){
        if(onPropSet(PROP_ID_startedOn,value)){
            this._startedOn = value;
            internalClearRefs(PROP_ID_startedOn);
            
        }
    }
    
    /**
     * Updated On: UPDATED_ON
     */
    public final java.time.LocalDateTime getUpdatedOn(){
         onPropGet(PROP_ID_updatedOn);
         return _updatedOn;
    }

    /**
     * Updated On: UPDATED_ON
     */
    public final void setUpdatedOn(java.time.LocalDateTime value){
        if(onPropSet(PROP_ID_updatedOn,value)){
            this._updatedOn = value;
            internalClearRefs(PROP_ID_updatedOn);
            
        }
    }
    
    /**
     * Source Row Count: SOURCE_ROW_COUNT
     */
    public final java.lang.Integer getSourceRowCount(){
         onPropGet(PROP_ID_sourceRowCount);
         return _sourceRowCount;
    }

    /**
     * Source Row Count: SOURCE_ROW_COUNT
     */
    public final void setSourceRowCount(java.lang.Integer value){
        if(onPropSet(PROP_ID_sourceRowCount,value)){
            this._sourceRowCount = value;
            internalClearRefs(PROP_ID_sourceRowCount);
            
        }
    }
    
    /**
     * Mapped Row Count: MAPPED_ROW_COUNT
     */
    public final java.lang.Integer getMappedRowCount(){
         onPropGet(PROP_ID_mappedRowCount);
         return _mappedRowCount;
    }

    /**
     * Mapped Row Count: MAPPED_ROW_COUNT
     */
    public final void setMappedRowCount(java.lang.Integer value){
        if(onPropSet(PROP_ID_mappedRowCount,value)){
            this._mappedRowCount = value;
            internalClearRefs(PROP_ID_mappedRowCount);
            
        }
    }
    
    /**
     * Detail: DETAIL
     */
    public final java.lang.String getDetail(){
         onPropGet(PROP_ID_detail);
         return _detail;
    }

    /**
     * Detail: DETAIL
     */
    public final void setDetail(java.lang.String value){
        if(onPropSet(PROP_ID_detail,value)){
            this._detail = value;
            internalClearRefs(PROP_ID_detail);
            
        }
    }
    
}
// resume CPD analysis - CPD-ON
