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

import io.nop.db.migration.entity.NopDbMigrationChange;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  Migration Change: nop_db_migration_change
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopDbMigrationChange extends DynamicOrmEntity{
    
    /* Version: VERSION VARCHAR */
    public static final String PROP_NAME_version = "version";
    public static final int PROP_ID_version = 1;
    
    /* Attempt: ATTEMPT INTEGER */
    public static final String PROP_NAME_attempt = "attempt";
    public static final int PROP_ID_attempt = 2;
    
    /* Change ID: CHANGE_ID VARCHAR */
    public static final String PROP_NAME_changeId = "changeId";
    public static final int PROP_ID_changeId = 3;
    
    /* Run Kind: RUN_KIND VARCHAR */
    public static final String PROP_NAME_runKind = "runKind";
    public static final int PROP_ID_runKind = 4;
    
    /* Apply Attempt: APPLY_ATTEMPT INTEGER */
    public static final String PROP_NAME_applyAttempt = "applyAttempt";
    public static final int PROP_ID_applyAttempt = 5;
    
    /* Change Order: CHANGE_ORDER INTEGER */
    public static final String PROP_NAME_changeOrder = "changeOrder";
    public static final int PROP_ID_changeOrder = 6;
    
    /* Change Type: CHANGE_TYPE VARCHAR */
    public static final String PROP_NAME_changeType = "changeType";
    public static final int PROP_ID_changeType = 7;
    
    /* State: STATE VARCHAR */
    public static final String PROP_NAME_state = "state";
    public static final int PROP_ID_state = 8;
    
    /* Checksum: CHECKSUM VARCHAR */
    public static final String PROP_NAME_checksum = "checksum";
    public static final int PROP_ID_checksum = 9;
    
    /* Checksum Version: CHECKSUM_VERSION VARCHAR */
    public static final String PROP_NAME_checksumVersion = "checksumVersion";
    public static final int PROP_ID_checksumVersion = 10;
    
    /* Execution Time: EXECUTION_TIME BIGINT */
    public static final String PROP_NAME_executionTime = "executionTime";
    public static final int PROP_ID_executionTime = 11;
    
    /* Error Code: ERROR_CODE VARCHAR */
    public static final String PROP_NAME_errorCode = "errorCode";
    public static final int PROP_ID_errorCode = 12;
    
    /* Error Message: ERROR_MESSAGE CLOB */
    public static final String PROP_NAME_errorMessage = "errorMessage";
    public static final int PROP_ID_errorMessage = 13;
    
    /* Compensated By Attempt: COMPENSATED_BY_ATTEMPT INTEGER */
    public static final String PROP_NAME_compensatedByAttempt = "compensatedByAttempt";
    public static final int PROP_ID_compensatedByAttempt = 14;
    
    /* Installed On: INSTALLED_ON TIMESTAMP */
    public static final String PROP_NAME_installedOn = "installedOn";
    public static final int PROP_ID_installedOn = 15;
    
    /* Before Image Status: BEFORE_IMAGE_STATUS VARCHAR */
    public static final String PROP_NAME_beforeImageStatus = "beforeImageStatus";
    public static final int PROP_ID_beforeImageStatus = 16;
    
    /* Before Image Kind: BEFORE_IMAGE_KIND VARCHAR */
    public static final String PROP_NAME_beforeImageKind = "beforeImageKind";
    public static final int PROP_ID_beforeImageKind = 17;
    
    /* Before Image Reason: BEFORE_IMAGE_REASON VARCHAR */
    public static final String PROP_NAME_beforeImageReason = "beforeImageReason";
    public static final int PROP_ID_beforeImageReason = 18;
    
    /* Before Image: BEFORE_IMAGE CLOB */
    public static final String PROP_NAME_beforeImage = "beforeImage";
    public static final int PROP_ID_beforeImage = 19;
    

    private static int _PROP_ID_BOUND = 20;

    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_version,PROP_NAME_attempt,PROP_NAME_changeId);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_version,PROP_ID_attempt,PROP_ID_changeId};

    private static final String[] PROP_ID_TO_NAME = new String[20];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_version] = PROP_NAME_version;
          PROP_NAME_TO_ID.put(PROP_NAME_version, PROP_ID_version);
      
          PROP_ID_TO_NAME[PROP_ID_attempt] = PROP_NAME_attempt;
          PROP_NAME_TO_ID.put(PROP_NAME_attempt, PROP_ID_attempt);
      
          PROP_ID_TO_NAME[PROP_ID_changeId] = PROP_NAME_changeId;
          PROP_NAME_TO_ID.put(PROP_NAME_changeId, PROP_ID_changeId);
      
          PROP_ID_TO_NAME[PROP_ID_runKind] = PROP_NAME_runKind;
          PROP_NAME_TO_ID.put(PROP_NAME_runKind, PROP_ID_runKind);
      
          PROP_ID_TO_NAME[PROP_ID_applyAttempt] = PROP_NAME_applyAttempt;
          PROP_NAME_TO_ID.put(PROP_NAME_applyAttempt, PROP_ID_applyAttempt);
      
          PROP_ID_TO_NAME[PROP_ID_changeOrder] = PROP_NAME_changeOrder;
          PROP_NAME_TO_ID.put(PROP_NAME_changeOrder, PROP_ID_changeOrder);
      
          PROP_ID_TO_NAME[PROP_ID_changeType] = PROP_NAME_changeType;
          PROP_NAME_TO_ID.put(PROP_NAME_changeType, PROP_ID_changeType);
      
          PROP_ID_TO_NAME[PROP_ID_state] = PROP_NAME_state;
          PROP_NAME_TO_ID.put(PROP_NAME_state, PROP_ID_state);
      
          PROP_ID_TO_NAME[PROP_ID_checksum] = PROP_NAME_checksum;
          PROP_NAME_TO_ID.put(PROP_NAME_checksum, PROP_ID_checksum);
      
          PROP_ID_TO_NAME[PROP_ID_checksumVersion] = PROP_NAME_checksumVersion;
          PROP_NAME_TO_ID.put(PROP_NAME_checksumVersion, PROP_ID_checksumVersion);
      
          PROP_ID_TO_NAME[PROP_ID_executionTime] = PROP_NAME_executionTime;
          PROP_NAME_TO_ID.put(PROP_NAME_executionTime, PROP_ID_executionTime);
      
          PROP_ID_TO_NAME[PROP_ID_errorCode] = PROP_NAME_errorCode;
          PROP_NAME_TO_ID.put(PROP_NAME_errorCode, PROP_ID_errorCode);
      
          PROP_ID_TO_NAME[PROP_ID_errorMessage] = PROP_NAME_errorMessage;
          PROP_NAME_TO_ID.put(PROP_NAME_errorMessage, PROP_ID_errorMessage);
      
          PROP_ID_TO_NAME[PROP_ID_compensatedByAttempt] = PROP_NAME_compensatedByAttempt;
          PROP_NAME_TO_ID.put(PROP_NAME_compensatedByAttempt, PROP_ID_compensatedByAttempt);
      
          PROP_ID_TO_NAME[PROP_ID_installedOn] = PROP_NAME_installedOn;
          PROP_NAME_TO_ID.put(PROP_NAME_installedOn, PROP_ID_installedOn);
      
          PROP_ID_TO_NAME[PROP_ID_beforeImageStatus] = PROP_NAME_beforeImageStatus;
          PROP_NAME_TO_ID.put(PROP_NAME_beforeImageStatus, PROP_ID_beforeImageStatus);
      
          PROP_ID_TO_NAME[PROP_ID_beforeImageKind] = PROP_NAME_beforeImageKind;
          PROP_NAME_TO_ID.put(PROP_NAME_beforeImageKind, PROP_ID_beforeImageKind);
      
          PROP_ID_TO_NAME[PROP_ID_beforeImageReason] = PROP_NAME_beforeImageReason;
          PROP_NAME_TO_ID.put(PROP_NAME_beforeImageReason, PROP_ID_beforeImageReason);
      
          PROP_ID_TO_NAME[PROP_ID_beforeImage] = PROP_NAME_beforeImage;
          PROP_NAME_TO_ID.put(PROP_NAME_beforeImage, PROP_ID_beforeImage);
      
    }

    
    /* Version: VERSION */
    private java.lang.String _version;
    
    /* Attempt: ATTEMPT */
    private java.lang.Integer _attempt;
    
    /* Change ID: CHANGE_ID */
    private java.lang.String _changeId;
    
    /* Run Kind: RUN_KIND */
    private java.lang.String _runKind;
    
    /* Apply Attempt: APPLY_ATTEMPT */
    private java.lang.Integer _applyAttempt;
    
    /* Change Order: CHANGE_ORDER */
    private java.lang.Integer _changeOrder;
    
    /* Change Type: CHANGE_TYPE */
    private java.lang.String _changeType;
    
    /* State: STATE */
    private java.lang.String _state;
    
    /* Checksum: CHECKSUM */
    private java.lang.String _checksum;
    
    /* Checksum Version: CHECKSUM_VERSION */
    private java.lang.String _checksumVersion;
    
    /* Execution Time: EXECUTION_TIME */
    private java.lang.Long _executionTime;
    
    /* Error Code: ERROR_CODE */
    private java.lang.String _errorCode;
    
    /* Error Message: ERROR_MESSAGE */
    private java.lang.String _errorMessage;
    
    /* Compensated By Attempt: COMPENSATED_BY_ATTEMPT */
    private java.lang.Integer _compensatedByAttempt;
    
    /* Installed On: INSTALLED_ON */
    private java.time.LocalDateTime _installedOn;
    
    /* Before Image Status: BEFORE_IMAGE_STATUS */
    private java.lang.String _beforeImageStatus;
    
    /* Before Image Kind: BEFORE_IMAGE_KIND */
    private java.lang.String _beforeImageKind;
    
    /* Before Image Reason: BEFORE_IMAGE_REASON */
    private java.lang.String _beforeImageReason;
    
    /* Before Image: BEFORE_IMAGE */
    private java.lang.String _beforeImage;
    

    public _NopDbMigrationChange(){
        // for debug
    }

    protected NopDbMigrationChange newInstance(){
        NopDbMigrationChange entity = new NopDbMigrationChange();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopDbMigrationChange cloneInstance() {
        NopDbMigrationChange entity = newInstance();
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
      return "io.nop.db.migration.entity.NopDbMigrationChange";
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
    
        return buildCompositeId(PK_PROP_NAMES,PK_PROP_IDS);
     
    }

    @Override
    public boolean orm_isPrimary(int propId) {
        
            return propId == PROP_ID_version || propId == PROP_ID_attempt || propId == PROP_ID_changeId;
          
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
        
            case PROP_ID_attempt:
               return getAttempt();
        
            case PROP_ID_changeId:
               return getChangeId();
        
            case PROP_ID_runKind:
               return getRunKind();
        
            case PROP_ID_applyAttempt:
               return getApplyAttempt();
        
            case PROP_ID_changeOrder:
               return getChangeOrder();
        
            case PROP_ID_changeType:
               return getChangeType();
        
            case PROP_ID_state:
               return getState();
        
            case PROP_ID_checksum:
               return getChecksum();
        
            case PROP_ID_checksumVersion:
               return getChecksumVersion();
        
            case PROP_ID_executionTime:
               return getExecutionTime();
        
            case PROP_ID_errorCode:
               return getErrorCode();
        
            case PROP_ID_errorMessage:
               return getErrorMessage();
        
            case PROP_ID_compensatedByAttempt:
               return getCompensatedByAttempt();
        
            case PROP_ID_installedOn:
               return getInstalledOn();
        
            case PROP_ID_beforeImageStatus:
               return getBeforeImageStatus();
        
            case PROP_ID_beforeImageKind:
               return getBeforeImageKind();
        
            case PROP_ID_beforeImageReason:
               return getBeforeImageReason();
        
            case PROP_ID_beforeImage:
               return getBeforeImage();
        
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
        
            case PROP_ID_attempt:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_attempt));
               }
               setAttempt(typedValue);
               break;
            }
        
            case PROP_ID_changeId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_changeId));
               }
               setChangeId(typedValue);
               break;
            }
        
            case PROP_ID_runKind:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_runKind));
               }
               setRunKind(typedValue);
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
        
            case PROP_ID_changeOrder:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_changeOrder));
               }
               setChangeOrder(typedValue);
               break;
            }
        
            case PROP_ID_changeType:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_changeType));
               }
               setChangeType(typedValue);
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
        
            case PROP_ID_compensatedByAttempt:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_compensatedByAttempt));
               }
               setCompensatedByAttempt(typedValue);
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
        
            case PROP_ID_beforeImageStatus:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_beforeImageStatus));
               }
               setBeforeImageStatus(typedValue);
               break;
            }
        
            case PROP_ID_beforeImageKind:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_beforeImageKind));
               }
               setBeforeImageKind(typedValue);
               break;
            }
        
            case PROP_ID_beforeImageReason:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_beforeImageReason));
               }
               setBeforeImageReason(typedValue);
               break;
            }
        
            case PROP_ID_beforeImage:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_beforeImage));
               }
               setBeforeImage(typedValue);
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
        
            case PROP_ID_attempt:{
               onInitProp(propId);
               this._attempt = (java.lang.Integer)value;
               orm_id(); // 如果是设置主键字段，则触发watcher
               break;
            }
        
            case PROP_ID_changeId:{
               onInitProp(propId);
               this._changeId = (java.lang.String)value;
               orm_id(); // 如果是设置主键字段，则触发watcher
               break;
            }
        
            case PROP_ID_runKind:{
               onInitProp(propId);
               this._runKind = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_applyAttempt:{
               onInitProp(propId);
               this._applyAttempt = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_changeOrder:{
               onInitProp(propId);
               this._changeOrder = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_changeType:{
               onInitProp(propId);
               this._changeType = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_state:{
               onInitProp(propId);
               this._state = (java.lang.String)value;
               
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
        
            case PROP_ID_compensatedByAttempt:{
               onInitProp(propId);
               this._compensatedByAttempt = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_installedOn:{
               onInitProp(propId);
               this._installedOn = (java.time.LocalDateTime)value;
               
               break;
            }
        
            case PROP_ID_beforeImageStatus:{
               onInitProp(propId);
               this._beforeImageStatus = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_beforeImageKind:{
               onInitProp(propId);
               this._beforeImageKind = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_beforeImageReason:{
               onInitProp(propId);
               this._beforeImageReason = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_beforeImage:{
               onInitProp(propId);
               this._beforeImage = (java.lang.String)value;
               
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
            orm_id();
        }
    }
    
    /**
     * Change ID: CHANGE_ID
     */
    public final java.lang.String getChangeId(){
         onPropGet(PROP_ID_changeId);
         return _changeId;
    }

    /**
     * Change ID: CHANGE_ID
     */
    public final void setChangeId(java.lang.String value){
        if(onPropSet(PROP_ID_changeId,value)){
            this._changeId = value;
            internalClearRefs(PROP_ID_changeId);
            orm_id();
        }
    }
    
    /**
     * Run Kind: RUN_KIND
     */
    public final java.lang.String getRunKind(){
         onPropGet(PROP_ID_runKind);
         return _runKind;
    }

    /**
     * Run Kind: RUN_KIND
     */
    public final void setRunKind(java.lang.String value){
        if(onPropSet(PROP_ID_runKind,value)){
            this._runKind = value;
            internalClearRefs(PROP_ID_runKind);
            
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
     * Change Order: CHANGE_ORDER
     */
    public final java.lang.Integer getChangeOrder(){
         onPropGet(PROP_ID_changeOrder);
         return _changeOrder;
    }

    /**
     * Change Order: CHANGE_ORDER
     */
    public final void setChangeOrder(java.lang.Integer value){
        if(onPropSet(PROP_ID_changeOrder,value)){
            this._changeOrder = value;
            internalClearRefs(PROP_ID_changeOrder);
            
        }
    }
    
    /**
     * Change Type: CHANGE_TYPE
     */
    public final java.lang.String getChangeType(){
         onPropGet(PROP_ID_changeType);
         return _changeType;
    }

    /**
     * Change Type: CHANGE_TYPE
     */
    public final void setChangeType(java.lang.String value){
        if(onPropSet(PROP_ID_changeType,value)){
            this._changeType = value;
            internalClearRefs(PROP_ID_changeType);
            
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
     * Compensated By Attempt: COMPENSATED_BY_ATTEMPT
     */
    public final java.lang.Integer getCompensatedByAttempt(){
         onPropGet(PROP_ID_compensatedByAttempt);
         return _compensatedByAttempt;
    }

    /**
     * Compensated By Attempt: COMPENSATED_BY_ATTEMPT
     */
    public final void setCompensatedByAttempt(java.lang.Integer value){
        if(onPropSet(PROP_ID_compensatedByAttempt,value)){
            this._compensatedByAttempt = value;
            internalClearRefs(PROP_ID_compensatedByAttempt);
            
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
     * Before Image Status: BEFORE_IMAGE_STATUS
     */
    public final java.lang.String getBeforeImageStatus(){
         onPropGet(PROP_ID_beforeImageStatus);
         return _beforeImageStatus;
    }

    /**
     * Before Image Status: BEFORE_IMAGE_STATUS
     */
    public final void setBeforeImageStatus(java.lang.String value){
        if(onPropSet(PROP_ID_beforeImageStatus,value)){
            this._beforeImageStatus = value;
            internalClearRefs(PROP_ID_beforeImageStatus);
            
        }
    }
    
    /**
     * Before Image Kind: BEFORE_IMAGE_KIND
     */
    public final java.lang.String getBeforeImageKind(){
         onPropGet(PROP_ID_beforeImageKind);
         return _beforeImageKind;
    }

    /**
     * Before Image Kind: BEFORE_IMAGE_KIND
     */
    public final void setBeforeImageKind(java.lang.String value){
        if(onPropSet(PROP_ID_beforeImageKind,value)){
            this._beforeImageKind = value;
            internalClearRefs(PROP_ID_beforeImageKind);
            
        }
    }
    
    /**
     * Before Image Reason: BEFORE_IMAGE_REASON
     */
    public final java.lang.String getBeforeImageReason(){
         onPropGet(PROP_ID_beforeImageReason);
         return _beforeImageReason;
    }

    /**
     * Before Image Reason: BEFORE_IMAGE_REASON
     */
    public final void setBeforeImageReason(java.lang.String value){
        if(onPropSet(PROP_ID_beforeImageReason,value)){
            this._beforeImageReason = value;
            internalClearRefs(PROP_ID_beforeImageReason);
            
        }
    }
    
    /**
     * Before Image: BEFORE_IMAGE
     */
    public final java.lang.String getBeforeImage(){
         onPropGet(PROP_ID_beforeImage);
         return _beforeImage;
    }

    /**
     * Before Image: BEFORE_IMAGE
     */
    public final void setBeforeImage(java.lang.String value){
        if(onPropSet(PROP_ID_beforeImage,value)){
            this._beforeImage = value;
            internalClearRefs(PROP_ID_beforeImage);
            
        }
    }
    
}
// resume CPD analysis - CPD-ON
