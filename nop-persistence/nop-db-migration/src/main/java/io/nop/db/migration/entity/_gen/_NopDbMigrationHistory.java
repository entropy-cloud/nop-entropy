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

import io.nop.db.migration.entity.NopDbMigrationHistory;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  Migration History: nop_db_migration_history
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopDbMigrationHistory extends DynamicOrmEntity{
    
    /* Version: VERSION VARCHAR */
    public static final String PROP_NAME_version = "version";
    public static final int PROP_ID_version = 1;
    
    /* State: STATE VARCHAR */
    public static final String PROP_NAME_state = "state";
    public static final int PROP_ID_state = 2;
    
    /* Attempt: ATTEMPT INTEGER */
    public static final String PROP_NAME_attempt = "attempt";
    public static final int PROP_ID_attempt = 3;
    
    /* Attempt Kind: ATTEMPT_KIND VARCHAR */
    public static final String PROP_NAME_attemptKind = "attemptKind";
    public static final int PROP_ID_attemptKind = 4;
    
    /* Apply Attempt: APPLY_ATTEMPT INTEGER */
    public static final String PROP_NAME_applyAttempt = "applyAttempt";
    public static final int PROP_ID_applyAttempt = 5;
    
    /* Type: TYPE VARCHAR */
    public static final String PROP_NAME_type = "type";
    public static final int PROP_ID_type = 6;
    
    /* Description: DESCRIPTION VARCHAR */
    public static final String PROP_NAME_description = "description";
    public static final int PROP_ID_description = 7;
    
    /* Script Location: SCRIPT_LOCATION VARCHAR */
    public static final String PROP_NAME_scriptLocation = "scriptLocation";
    public static final int PROP_ID_scriptLocation = 8;
    
    /* Checksum: CHECKSUM VARCHAR */
    public static final String PROP_NAME_checksum = "checksum";
    public static final int PROP_ID_checksum = 9;
    
    /* Checksum Version: CHECKSUM_VERSION VARCHAR */
    public static final String PROP_NAME_checksumVersion = "checksumVersion";
    public static final int PROP_ID_checksumVersion = 10;
    
    /* Installed On: INSTALLED_ON TIMESTAMP */
    public static final String PROP_NAME_installedOn = "installedOn";
    public static final int PROP_ID_installedOn = 11;
    
    /* Installed By: INSTALLED_BY VARCHAR */
    public static final String PROP_NAME_installedBy = "installedBy";
    public static final int PROP_ID_installedBy = 12;
    
    /* Execution Time: EXECUTION_TIME BIGINT */
    public static final String PROP_NAME_executionTime = "executionTime";
    public static final int PROP_ID_executionTime = 13;
    
    /* Error Code: ERROR_CODE VARCHAR */
    public static final String PROP_NAME_errorCode = "errorCode";
    public static final int PROP_ID_errorCode = 14;
    
    /* Error Message: ERROR_MESSAGE CLOB */
    public static final String PROP_NAME_errorMessage = "errorMessage";
    public static final int PROP_ID_errorMessage = 15;
    
    /* Context: CONTEXT VARCHAR */
    public static final String PROP_NAME_context = "context";
    public static final int PROP_ID_context = 16;
    
    /* Labels: LABELS VARCHAR */
    public static final String PROP_NAME_labels = "labels";
    public static final int PROP_ID_labels = 17;
    
    /* Baseline: BASELINE BOOLEAN */
    public static final String PROP_NAME_baseline = "baseline";
    public static final int PROP_ID_baseline = 18;
    
    /* Fake: FAKE BOOLEAN */
    public static final String PROP_NAME_fake = "fake";
    public static final int PROP_ID_fake = 19;
    
    /* Create Time: CREATE_TIME TIMESTAMP */
    public static final String PROP_NAME_createTime = "createTime";
    public static final int PROP_ID_createTime = 20;
    
    /* Update Time: UPDATE_TIME TIMESTAMP */
    public static final String PROP_NAME_updateTime = "updateTime";
    public static final int PROP_ID_updateTime = 21;
    

    private static int _PROP_ID_BOUND = 22;

    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_version);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_version};

    private static final String[] PROP_ID_TO_NAME = new String[22];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_version] = PROP_NAME_version;
          PROP_NAME_TO_ID.put(PROP_NAME_version, PROP_ID_version);
      
          PROP_ID_TO_NAME[PROP_ID_state] = PROP_NAME_state;
          PROP_NAME_TO_ID.put(PROP_NAME_state, PROP_ID_state);
      
          PROP_ID_TO_NAME[PROP_ID_attempt] = PROP_NAME_attempt;
          PROP_NAME_TO_ID.put(PROP_NAME_attempt, PROP_ID_attempt);
      
          PROP_ID_TO_NAME[PROP_ID_attemptKind] = PROP_NAME_attemptKind;
          PROP_NAME_TO_ID.put(PROP_NAME_attemptKind, PROP_ID_attemptKind);
      
          PROP_ID_TO_NAME[PROP_ID_applyAttempt] = PROP_NAME_applyAttempt;
          PROP_NAME_TO_ID.put(PROP_NAME_applyAttempt, PROP_ID_applyAttempt);
      
          PROP_ID_TO_NAME[PROP_ID_type] = PROP_NAME_type;
          PROP_NAME_TO_ID.put(PROP_NAME_type, PROP_ID_type);
      
          PROP_ID_TO_NAME[PROP_ID_description] = PROP_NAME_description;
          PROP_NAME_TO_ID.put(PROP_NAME_description, PROP_ID_description);
      
          PROP_ID_TO_NAME[PROP_ID_scriptLocation] = PROP_NAME_scriptLocation;
          PROP_NAME_TO_ID.put(PROP_NAME_scriptLocation, PROP_ID_scriptLocation);
      
          PROP_ID_TO_NAME[PROP_ID_checksum] = PROP_NAME_checksum;
          PROP_NAME_TO_ID.put(PROP_NAME_checksum, PROP_ID_checksum);
      
          PROP_ID_TO_NAME[PROP_ID_checksumVersion] = PROP_NAME_checksumVersion;
          PROP_NAME_TO_ID.put(PROP_NAME_checksumVersion, PROP_ID_checksumVersion);
      
          PROP_ID_TO_NAME[PROP_ID_installedOn] = PROP_NAME_installedOn;
          PROP_NAME_TO_ID.put(PROP_NAME_installedOn, PROP_ID_installedOn);
      
          PROP_ID_TO_NAME[PROP_ID_installedBy] = PROP_NAME_installedBy;
          PROP_NAME_TO_ID.put(PROP_NAME_installedBy, PROP_ID_installedBy);
      
          PROP_ID_TO_NAME[PROP_ID_executionTime] = PROP_NAME_executionTime;
          PROP_NAME_TO_ID.put(PROP_NAME_executionTime, PROP_ID_executionTime);
      
          PROP_ID_TO_NAME[PROP_ID_errorCode] = PROP_NAME_errorCode;
          PROP_NAME_TO_ID.put(PROP_NAME_errorCode, PROP_ID_errorCode);
      
          PROP_ID_TO_NAME[PROP_ID_errorMessage] = PROP_NAME_errorMessage;
          PROP_NAME_TO_ID.put(PROP_NAME_errorMessage, PROP_ID_errorMessage);
      
          PROP_ID_TO_NAME[PROP_ID_context] = PROP_NAME_context;
          PROP_NAME_TO_ID.put(PROP_NAME_context, PROP_ID_context);
      
          PROP_ID_TO_NAME[PROP_ID_labels] = PROP_NAME_labels;
          PROP_NAME_TO_ID.put(PROP_NAME_labels, PROP_ID_labels);
      
          PROP_ID_TO_NAME[PROP_ID_baseline] = PROP_NAME_baseline;
          PROP_NAME_TO_ID.put(PROP_NAME_baseline, PROP_ID_baseline);
      
          PROP_ID_TO_NAME[PROP_ID_fake] = PROP_NAME_fake;
          PROP_NAME_TO_ID.put(PROP_NAME_fake, PROP_ID_fake);
      
          PROP_ID_TO_NAME[PROP_ID_createTime] = PROP_NAME_createTime;
          PROP_NAME_TO_ID.put(PROP_NAME_createTime, PROP_ID_createTime);
      
          PROP_ID_TO_NAME[PROP_ID_updateTime] = PROP_NAME_updateTime;
          PROP_NAME_TO_ID.put(PROP_NAME_updateTime, PROP_ID_updateTime);
      
    }

    
    /* Version: VERSION */
    private java.lang.String _version;
    
    /* State: STATE */
    private java.lang.String _state;
    
    /* Attempt: ATTEMPT */
    private java.lang.Integer _attempt;
    
    /* Attempt Kind: ATTEMPT_KIND */
    private java.lang.String _attemptKind;
    
    /* Apply Attempt: APPLY_ATTEMPT */
    private java.lang.Integer _applyAttempt;
    
    /* Type: TYPE */
    private java.lang.String _type;
    
    /* Description: DESCRIPTION */
    private java.lang.String _description;
    
    /* Script Location: SCRIPT_LOCATION */
    private java.lang.String _scriptLocation;
    
    /* Checksum: CHECKSUM */
    private java.lang.String _checksum;
    
    /* Checksum Version: CHECKSUM_VERSION */
    private java.lang.String _checksumVersion;
    
    /* Installed On: INSTALLED_ON */
    private java.time.LocalDateTime _installedOn;
    
    /* Installed By: INSTALLED_BY */
    private java.lang.String _installedBy;
    
    /* Execution Time: EXECUTION_TIME */
    private java.lang.Long _executionTime;
    
    /* Error Code: ERROR_CODE */
    private java.lang.String _errorCode;
    
    /* Error Message: ERROR_MESSAGE */
    private java.lang.String _errorMessage;
    
    /* Context: CONTEXT */
    private java.lang.String _context;
    
    /* Labels: LABELS */
    private java.lang.String _labels;
    
    /* Baseline: BASELINE */
    private java.lang.Boolean _baseline;
    
    /* Fake: FAKE */
    private java.lang.Boolean _fake;
    
    /* Create Time: CREATE_TIME */
    private java.time.LocalDateTime _createTime;
    
    /* Update Time: UPDATE_TIME */
    private java.time.LocalDateTime _updateTime;
    

    public _NopDbMigrationHistory(){
        // for debug
    }

    protected NopDbMigrationHistory newInstance(){
        NopDbMigrationHistory entity = new NopDbMigrationHistory();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopDbMigrationHistory cloneInstance() {
        NopDbMigrationHistory entity = newInstance();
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
      return "io.nop.db.migration.entity.NopDbMigrationHistory";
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
    
        return buildSimpleId(PROP_ID_version);
     
    }

    @Override
    public boolean orm_isPrimary(int propId) {
        
            return propId == PROP_ID_version;
          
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
        
            case PROP_ID_version:
               return getVersion();
        
            case PROP_ID_state:
               return getState();
        
            case PROP_ID_attempt:
               return getAttempt();
        
            case PROP_ID_attemptKind:
               return getAttemptKind();
        
            case PROP_ID_applyAttempt:
               return getApplyAttempt();
        
            case PROP_ID_type:
               return getType();
        
            case PROP_ID_description:
               return getDescription();
        
            case PROP_ID_scriptLocation:
               return getScriptLocation();
        
            case PROP_ID_checksum:
               return getChecksum();
        
            case PROP_ID_checksumVersion:
               return getChecksumVersion();
        
            case PROP_ID_installedOn:
               return getInstalledOn();
        
            case PROP_ID_installedBy:
               return getInstalledBy();
        
            case PROP_ID_executionTime:
               return getExecutionTime();
        
            case PROP_ID_errorCode:
               return getErrorCode();
        
            case PROP_ID_errorMessage:
               return getErrorMessage();
        
            case PROP_ID_context:
               return getContext();
        
            case PROP_ID_labels:
               return getLabels();
        
            case PROP_ID_baseline:
               return getBaseline();
        
            case PROP_ID_fake:
               return getFake();
        
            case PROP_ID_createTime:
               return getCreateTime();
        
            case PROP_ID_updateTime:
               return getUpdateTime();
        
           default:
              return super.orm_propValue(propId);
        }
    }

    

    @Override
    public void orm_propValue(int propId, Object value){
        switch(propId){
        
            case PROP_ID_version:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_version));
               }
               setVersion(typedValue);
               break;
            }
        
            case PROP_ID_state:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_state));
               }
               setState(typedValue);
               break;
            }
        
            case PROP_ID_attempt:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_attempt));
               }
               setAttempt(typedValue);
               break;
            }
        
            case PROP_ID_attemptKind:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_attemptKind));
               }
               setAttemptKind(typedValue);
               break;
            }
        
            case PROP_ID_applyAttempt:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_applyAttempt));
               }
               setApplyAttempt(typedValue);
               break;
            }
        
            case PROP_ID_type:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_type));
               }
               setType(typedValue);
               break;
            }
        
            case PROP_ID_description:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_description));
               }
               setDescription(typedValue);
               break;
            }
        
            case PROP_ID_scriptLocation:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_scriptLocation));
               }
               setScriptLocation(typedValue);
               break;
            }
        
            case PROP_ID_checksum:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_checksum));
               }
               setChecksum(typedValue);
               break;
            }
        
            case PROP_ID_checksumVersion:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_checksumVersion));
               }
               setChecksumVersion(typedValue);
               break;
            }
        
            case PROP_ID_installedOn:{
               java.time.LocalDateTime typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLocalDateTime(value,
                       err-> newTypeConversionError(PROP_NAME_installedOn));
               }
               setInstalledOn(typedValue);
               break;
            }
        
            case PROP_ID_installedBy:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_installedBy));
               }
               setInstalledBy(typedValue);
               break;
            }
        
            case PROP_ID_executionTime:{
               java.lang.Long typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLong(value,
                       err-> newTypeConversionError(PROP_NAME_executionTime));
               }
               setExecutionTime(typedValue);
               break;
            }
        
            case PROP_ID_errorCode:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_errorCode));
               }
               setErrorCode(typedValue);
               break;
            }
        
            case PROP_ID_errorMessage:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_errorMessage));
               }
               setErrorMessage(typedValue);
               break;
            }
        
            case PROP_ID_context:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_context));
               }
               setContext(typedValue);
               break;
            }
        
            case PROP_ID_labels:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_labels));
               }
               setLabels(typedValue);
               break;
            }
        
            case PROP_ID_baseline:{
               java.lang.Boolean typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toBoolean(value,
                       err-> newTypeConversionError(PROP_NAME_baseline));
               }
               setBaseline(typedValue);
               break;
            }
        
            case PROP_ID_fake:{
               java.lang.Boolean typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toBoolean(value,
                       err-> newTypeConversionError(PROP_NAME_fake));
               }
               setFake(typedValue);
               break;
            }
        
            case PROP_ID_createTime:{
               java.time.LocalDateTime typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLocalDateTime(value,
                       err-> newTypeConversionError(PROP_NAME_createTime));
               }
               setCreateTime(typedValue);
               break;
            }
        
            case PROP_ID_updateTime:{
               java.time.LocalDateTime typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toLocalDateTime(value,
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
        
            case PROP_ID_version:{
               onInitProp(propId);
               this._version = (java.lang.String)value;
               orm_id(); // 如果是设置主键字段，则触发watcher
               break;
            }
        
            case PROP_ID_state:{
               onInitProp(propId);
               this._state = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_attempt:{
               onInitProp(propId);
               this._attempt = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_attemptKind:{
               onInitProp(propId);
               this._attemptKind = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_applyAttempt:{
               onInitProp(propId);
               this._applyAttempt = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_type:{
               onInitProp(propId);
               this._type = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_description:{
               onInitProp(propId);
               this._description = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_scriptLocation:{
               onInitProp(propId);
               this._scriptLocation = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_checksum:{
               onInitProp(propId);
               this._checksum = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_checksumVersion:{
               onInitProp(propId);
               this._checksumVersion = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_installedOn:{
               onInitProp(propId);
               this._installedOn = (java.time.LocalDateTime)value;
               
               break;
            }
        
            case PROP_ID_installedBy:{
               onInitProp(propId);
               this._installedBy = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_executionTime:{
               onInitProp(propId);
               this._executionTime = (java.lang.Long)value;
               
               break;
            }
        
            case PROP_ID_errorCode:{
               onInitProp(propId);
               this._errorCode = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_errorMessage:{
               onInitProp(propId);
               this._errorMessage = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_context:{
               onInitProp(propId);
               this._context = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_labels:{
               onInitProp(propId);
               this._labels = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_baseline:{
               onInitProp(propId);
               this._baseline = (java.lang.Boolean)value;
               
               break;
            }
        
            case PROP_ID_fake:{
               onInitProp(propId);
               this._fake = (java.lang.Boolean)value;
               
               break;
            }
        
            case PROP_ID_createTime:{
               onInitProp(propId);
               this._createTime = (java.time.LocalDateTime)value;
               
               break;
            }
        
            case PROP_ID_updateTime:{
               onInitProp(propId);
               this._updateTime = (java.time.LocalDateTime)value;
               
               break;
            }
        
           default:
              super.orm_internalSet(propId,value);
        }
    }

    
    /**
     * Version: VERSION
     */
    public final java.lang.String getVersion(){
         onPropGet(PROP_ID_version);
         return _version;
    }

    /**
     * Version: VERSION
     */
    public final void setVersion(java.lang.String value){
        if(onPropSet(PROP_ID_version,value)){
            this._version = value;
            internalClearRefs(PROP_ID_version);
            orm_id();
        }
    }
    
    /**
     * State: STATE
     */
    public final java.lang.String getState(){
         onPropGet(PROP_ID_state);
         return _state;
    }

    /**
     * State: STATE
     */
    public final void setState(java.lang.String value){
        if(onPropSet(PROP_ID_state,value)){
            this._state = value;
            internalClearRefs(PROP_ID_state);
            
        }
    }
    
    /**
     * Attempt: ATTEMPT
     */
    public final java.lang.Integer getAttempt(){
         onPropGet(PROP_ID_attempt);
         return _attempt;
    }

    /**
     * Attempt: ATTEMPT
     */
    public final void setAttempt(java.lang.Integer value){
        if(onPropSet(PROP_ID_attempt,value)){
            this._attempt = value;
            internalClearRefs(PROP_ID_attempt);
            
        }
    }
    
    /**
     * Attempt Kind: ATTEMPT_KIND
     */
    public final java.lang.String getAttemptKind(){
         onPropGet(PROP_ID_attemptKind);
         return _attemptKind;
    }

    /**
     * Attempt Kind: ATTEMPT_KIND
     */
    public final void setAttemptKind(java.lang.String value){
        if(onPropSet(PROP_ID_attemptKind,value)){
            this._attemptKind = value;
            internalClearRefs(PROP_ID_attemptKind);
            
        }
    }
    
    /**
     * Apply Attempt: APPLY_ATTEMPT
     */
    public final java.lang.Integer getApplyAttempt(){
         onPropGet(PROP_ID_applyAttempt);
         return _applyAttempt;
    }

    /**
     * Apply Attempt: APPLY_ATTEMPT
     */
    public final void setApplyAttempt(java.lang.Integer value){
        if(onPropSet(PROP_ID_applyAttempt,value)){
            this._applyAttempt = value;
            internalClearRefs(PROP_ID_applyAttempt);
            
        }
    }
    
    /**
     * Type: TYPE
     */
    public final java.lang.String getType(){
         onPropGet(PROP_ID_type);
         return _type;
    }

    /**
     * Type: TYPE
     */
    public final void setType(java.lang.String value){
        if(onPropSet(PROP_ID_type,value)){
            this._type = value;
            internalClearRefs(PROP_ID_type);
            
        }
    }
    
    /**
     * Description: DESCRIPTION
     */
    public final java.lang.String getDescription(){
         onPropGet(PROP_ID_description);
         return _description;
    }

    /**
     * Description: DESCRIPTION
     */
    public final void setDescription(java.lang.String value){
        if(onPropSet(PROP_ID_description,value)){
            this._description = value;
            internalClearRefs(PROP_ID_description);
            
        }
    }
    
    /**
     * Script Location: SCRIPT_LOCATION
     */
    public final java.lang.String getScriptLocation(){
         onPropGet(PROP_ID_scriptLocation);
         return _scriptLocation;
    }

    /**
     * Script Location: SCRIPT_LOCATION
     */
    public final void setScriptLocation(java.lang.String value){
        if(onPropSet(PROP_ID_scriptLocation,value)){
            this._scriptLocation = value;
            internalClearRefs(PROP_ID_scriptLocation);
            
        }
    }
    
    /**
     * Checksum: CHECKSUM
     */
    public final java.lang.String getChecksum(){
         onPropGet(PROP_ID_checksum);
         return _checksum;
    }

    /**
     * Checksum: CHECKSUM
     */
    public final void setChecksum(java.lang.String value){
        if(onPropSet(PROP_ID_checksum,value)){
            this._checksum = value;
            internalClearRefs(PROP_ID_checksum);
            
        }
    }
    
    /**
     * Checksum Version: CHECKSUM_VERSION
     */
    public final java.lang.String getChecksumVersion(){
         onPropGet(PROP_ID_checksumVersion);
         return _checksumVersion;
    }

    /**
     * Checksum Version: CHECKSUM_VERSION
     */
    public final void setChecksumVersion(java.lang.String value){
        if(onPropSet(PROP_ID_checksumVersion,value)){
            this._checksumVersion = value;
            internalClearRefs(PROP_ID_checksumVersion);
            
        }
    }
    
    /**
     * Installed On: INSTALLED_ON
     */
    public final java.time.LocalDateTime getInstalledOn(){
         onPropGet(PROP_ID_installedOn);
         return _installedOn;
    }

    /**
     * Installed On: INSTALLED_ON
     */
    public final void setInstalledOn(java.time.LocalDateTime value){
        if(onPropSet(PROP_ID_installedOn,value)){
            this._installedOn = value;
            internalClearRefs(PROP_ID_installedOn);
            
        }
    }
    
    /**
     * Installed By: INSTALLED_BY
     */
    public final java.lang.String getInstalledBy(){
         onPropGet(PROP_ID_installedBy);
         return _installedBy;
    }

    /**
     * Installed By: INSTALLED_BY
     */
    public final void setInstalledBy(java.lang.String value){
        if(onPropSet(PROP_ID_installedBy,value)){
            this._installedBy = value;
            internalClearRefs(PROP_ID_installedBy);
            
        }
    }
    
    /**
     * Execution Time: EXECUTION_TIME
     */
    public final java.lang.Long getExecutionTime(){
         onPropGet(PROP_ID_executionTime);
         return _executionTime;
    }

    /**
     * Execution Time: EXECUTION_TIME
     */
    public final void setExecutionTime(java.lang.Long value){
        if(onPropSet(PROP_ID_executionTime,value)){
            this._executionTime = value;
            internalClearRefs(PROP_ID_executionTime);
            
        }
    }
    
    /**
     * Error Code: ERROR_CODE
     */
    public final java.lang.String getErrorCode(){
         onPropGet(PROP_ID_errorCode);
         return _errorCode;
    }

    /**
     * Error Code: ERROR_CODE
     */
    public final void setErrorCode(java.lang.String value){
        if(onPropSet(PROP_ID_errorCode,value)){
            this._errorCode = value;
            internalClearRefs(PROP_ID_errorCode);
            
        }
    }
    
    /**
     * Error Message: ERROR_MESSAGE
     */
    public final java.lang.String getErrorMessage(){
         onPropGet(PROP_ID_errorMessage);
         return _errorMessage;
    }

    /**
     * Error Message: ERROR_MESSAGE
     */
    public final void setErrorMessage(java.lang.String value){
        if(onPropSet(PROP_ID_errorMessage,value)){
            this._errorMessage = value;
            internalClearRefs(PROP_ID_errorMessage);
            
        }
    }
    
    /**
     * Context: CONTEXT
     */
    public final java.lang.String getContext(){
         onPropGet(PROP_ID_context);
         return _context;
    }

    /**
     * Context: CONTEXT
     */
    public final void setContext(java.lang.String value){
        if(onPropSet(PROP_ID_context,value)){
            this._context = value;
            internalClearRefs(PROP_ID_context);
            
        }
    }
    
    /**
     * Labels: LABELS
     */
    public final java.lang.String getLabels(){
         onPropGet(PROP_ID_labels);
         return _labels;
    }

    /**
     * Labels: LABELS
     */
    public final void setLabels(java.lang.String value){
        if(onPropSet(PROP_ID_labels,value)){
            this._labels = value;
            internalClearRefs(PROP_ID_labels);
            
        }
    }
    
    /**
     * Baseline: BASELINE
     */
    public final java.lang.Boolean getBaseline(){
         onPropGet(PROP_ID_baseline);
         return _baseline;
    }

    /**
     * Baseline: BASELINE
     */
    public final void setBaseline(java.lang.Boolean value){
        if(onPropSet(PROP_ID_baseline,value)){
            this._baseline = value;
            internalClearRefs(PROP_ID_baseline);
            
        }
    }
    
    /**
     * Fake: FAKE
     */
    public final java.lang.Boolean getFake(){
         onPropGet(PROP_ID_fake);
         return _fake;
    }

    /**
     * Fake: FAKE
     */
    public final void setFake(java.lang.Boolean value){
        if(onPropSet(PROP_ID_fake,value)){
            this._fake = value;
            internalClearRefs(PROP_ID_fake);
            
        }
    }
    
    /**
     * Create Time: CREATE_TIME
     */
    public final java.time.LocalDateTime getCreateTime(){
         onPropGet(PROP_ID_createTime);
         return _createTime;
    }

    /**
     * Create Time: CREATE_TIME
     */
    public final void setCreateTime(java.time.LocalDateTime value){
        if(onPropSet(PROP_ID_createTime,value)){
            this._createTime = value;
            internalClearRefs(PROP_ID_createTime);
            
        }
    }
    
    /**
     * Update Time: UPDATE_TIME
     */
    public final java.time.LocalDateTime getUpdateTime(){
         onPropGet(PROP_ID_updateTime);
         return _updateTime;
    }

    /**
     * Update Time: UPDATE_TIME
     */
    public final void setUpdateTime(java.time.LocalDateTime value){
        if(onPropSet(PROP_ID_updateTime,value)){
            this._updateTime = value;
            internalClearRefs(PROP_ID_updateTime);
            
        }
    }
    
}
// resume CPD analysis - CPD-ON
