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

import io.nop.code.dao.entity.NopResourceDependency;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  资源依赖: nop_code_resource_dependency
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopResourceDependency extends DynamicOrmEntity{
    
    /* 依赖ID: ID VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* 索引ID: INDEX_ID VARCHAR */
    public static final String PROP_NAME_indexId = "indexId";
    public static final int PROP_ID_indexId = 2;
    
    /* 源资源路径: FROM_PATH VARCHAR */
    public static final String PROP_NAME_fromPath = "fromPath";
    public static final int PROP_ID_fromPath = 3;
    
    /* 目标资源路径: TO_PATH VARCHAR */
    public static final String PROP_NAME_toPath = "toPath";
    public static final int PROP_ID_toPath = 4;
    
    /* 边类型: EDGE_TYPE VARCHAR */
    public static final String PROP_NAME_edgeType = "edgeType";
    public static final int PROP_ID_edgeType = 5;
    
    /* Delta层: DELTA_LAYER VARCHAR */
    public static final String PROP_NAME_deltaLayer = "deltaLayer";
    public static final int PROP_ID_deltaLayer = 6;
    
    /* 层序: LAYER_PRIORITY INTEGER */
    public static final String PROP_NAME_layerPriority = "layerPriority";
    public static final int PROP_ID_layerPriority = 7;
    
    /* 所属模块: MODULE_ID VARCHAR */
    public static final String PROP_NAME_moduleId = "moduleId";
    public static final int PROP_ID_moduleId = 8;
    
    /* 是否已解析: RESOLVED BOOLEAN */
    public static final String PROP_NAME_resolved = "resolved";
    public static final int PROP_ID_resolved = 9;
    
    /* 是否启发式: HEURISTIC BOOLEAN */
    public static final String PROP_NAME_heuristic = "heuristic";
    public static final int PROP_ID_heuristic = 10;
    
    /* 提取器标识: EXTRACTOR_ID VARCHAR */
    public static final String PROP_NAME_extractorId = "extractorId";
    public static final int PROP_ID_extractorId = 11;
    
    /* 版本: VERSION INTEGER */
    public static final String PROP_NAME_version = "version";
    public static final int PROP_ID_version = 12;
    
    /* 创建时间: CREATE_TIME TIMESTAMP */
    public static final String PROP_NAME_createTime = "createTime";
    public static final int PROP_ID_createTime = 13;
    
    /* 更新时间: UPDATE_TIME TIMESTAMP */
    public static final String PROP_NAME_updateTime = "updateTime";
    public static final int PROP_ID_updateTime = 14;
    
    /* 扩展数据: EXT_DATA VARCHAR */
    public static final String PROP_NAME_extData = "extData";
    public static final int PROP_ID_extData = 15;
    

    private static int _PROP_ID_BOUND = 16;

    
    /* relation:  */
    public static final String PROP_NAME_index = "index";
    
    /* component:  */
    public static final String PROP_NAME_extDataComponent = "extDataComponent";
    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[16];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_indexId] = PROP_NAME_indexId;
          PROP_NAME_TO_ID.put(PROP_NAME_indexId, PROP_ID_indexId);
      
          PROP_ID_TO_NAME[PROP_ID_fromPath] = PROP_NAME_fromPath;
          PROP_NAME_TO_ID.put(PROP_NAME_fromPath, PROP_ID_fromPath);
      
          PROP_ID_TO_NAME[PROP_ID_toPath] = PROP_NAME_toPath;
          PROP_NAME_TO_ID.put(PROP_NAME_toPath, PROP_ID_toPath);
      
          PROP_ID_TO_NAME[PROP_ID_edgeType] = PROP_NAME_edgeType;
          PROP_NAME_TO_ID.put(PROP_NAME_edgeType, PROP_ID_edgeType);
      
          PROP_ID_TO_NAME[PROP_ID_deltaLayer] = PROP_NAME_deltaLayer;
          PROP_NAME_TO_ID.put(PROP_NAME_deltaLayer, PROP_ID_deltaLayer);
      
          PROP_ID_TO_NAME[PROP_ID_layerPriority] = PROP_NAME_layerPriority;
          PROP_NAME_TO_ID.put(PROP_NAME_layerPriority, PROP_ID_layerPriority);
      
          PROP_ID_TO_NAME[PROP_ID_moduleId] = PROP_NAME_moduleId;
          PROP_NAME_TO_ID.put(PROP_NAME_moduleId, PROP_ID_moduleId);
      
          PROP_ID_TO_NAME[PROP_ID_resolved] = PROP_NAME_resolved;
          PROP_NAME_TO_ID.put(PROP_NAME_resolved, PROP_ID_resolved);
      
          PROP_ID_TO_NAME[PROP_ID_heuristic] = PROP_NAME_heuristic;
          PROP_NAME_TO_ID.put(PROP_NAME_heuristic, PROP_ID_heuristic);
      
          PROP_ID_TO_NAME[PROP_ID_extractorId] = PROP_NAME_extractorId;
          PROP_NAME_TO_ID.put(PROP_NAME_extractorId, PROP_ID_extractorId);
      
          PROP_ID_TO_NAME[PROP_ID_version] = PROP_NAME_version;
          PROP_NAME_TO_ID.put(PROP_NAME_version, PROP_ID_version);
      
          PROP_ID_TO_NAME[PROP_ID_createTime] = PROP_NAME_createTime;
          PROP_NAME_TO_ID.put(PROP_NAME_createTime, PROP_ID_createTime);
      
          PROP_ID_TO_NAME[PROP_ID_updateTime] = PROP_NAME_updateTime;
          PROP_NAME_TO_ID.put(PROP_NAME_updateTime, PROP_ID_updateTime);
      
          PROP_ID_TO_NAME[PROP_ID_extData] = PROP_NAME_extData;
          PROP_NAME_TO_ID.put(PROP_NAME_extData, PROP_ID_extData);
      
    }

    
    /* 依赖ID: ID */
    private java.lang.String _id;
    
    /* 索引ID: INDEX_ID */
    private java.lang.String _indexId;
    
    /* 源资源路径: FROM_PATH */
    private java.lang.String _fromPath;
    
    /* 目标资源路径: TO_PATH */
    private java.lang.String _toPath;
    
    /* 边类型: EDGE_TYPE */
    private java.lang.String _edgeType;
    
    /* Delta层: DELTA_LAYER */
    private java.lang.String _deltaLayer;
    
    /* 层序: LAYER_PRIORITY */
    private java.lang.Integer _layerPriority;
    
    /* 所属模块: MODULE_ID */
    private java.lang.String _moduleId;
    
    /* 是否已解析: RESOLVED */
    private java.lang.Boolean _resolved;
    
    /* 是否启发式: HEURISTIC */
    private java.lang.Boolean _heuristic;
    
    /* 提取器标识: EXTRACTOR_ID */
    private java.lang.String _extractorId;
    
    /* 版本: VERSION */
    private java.lang.Integer _version;
    
    /* 创建时间: CREATE_TIME */
    private java.sql.Timestamp _createTime;
    
    /* 更新时间: UPDATE_TIME */
    private java.sql.Timestamp _updateTime;
    
    /* 扩展数据: EXT_DATA */
    private java.lang.String _extData;
    

    public _NopResourceDependency(){
        // for debug
    }

    protected NopResourceDependency newInstance(){
        NopResourceDependency entity = new NopResourceDependency();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopResourceDependency cloneInstance() {
        NopResourceDependency entity = newInstance();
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
      return "io.nop.code.dao.entity.NopResourceDependency";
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
        
            case PROP_ID_fromPath:
               return getFromPath();
        
            case PROP_ID_toPath:
               return getToPath();
        
            case PROP_ID_edgeType:
               return getEdgeType();
        
            case PROP_ID_deltaLayer:
               return getDeltaLayer();
        
            case PROP_ID_layerPriority:
               return getLayerPriority();
        
            case PROP_ID_moduleId:
               return getModuleId();
        
            case PROP_ID_resolved:
               return getResolved();
        
            case PROP_ID_heuristic:
               return getHeuristic();
        
            case PROP_ID_extractorId:
               return getExtractorId();
        
            case PROP_ID_version:
               return getVersion();
        
            case PROP_ID_createTime:
               return getCreateTime();
        
            case PROP_ID_updateTime:
               return getUpdateTime();
        
            case PROP_ID_extData:
               return getExtData();
        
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
        
            case PROP_ID_fromPath:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_fromPath));
               }
               setFromPath(typedValue);
               break;
            }
        
            case PROP_ID_toPath:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_toPath));
               }
               setToPath(typedValue);
               break;
            }
        
            case PROP_ID_edgeType:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_edgeType));
               }
               setEdgeType(typedValue);
               break;
            }
        
            case PROP_ID_deltaLayer:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_deltaLayer));
               }
               setDeltaLayer(typedValue);
               break;
            }
        
            case PROP_ID_layerPriority:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_layerPriority));
               }
               setLayerPriority(typedValue);
               break;
            }
        
            case PROP_ID_moduleId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_moduleId));
               }
               setModuleId(typedValue);
               break;
            }
        
            case PROP_ID_resolved:{
               java.lang.Boolean typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toBoolean(value,
                       err-> newTypeConversionError(PROP_NAME_resolved));
               }
               setResolved(typedValue);
               break;
            }
        
            case PROP_ID_heuristic:{
               java.lang.Boolean typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toBoolean(value,
                       err-> newTypeConversionError(PROP_NAME_heuristic));
               }
               setHeuristic(typedValue);
               break;
            }
        
            case PROP_ID_extractorId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_extractorId));
               }
               setExtractorId(typedValue);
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
        
            case PROP_ID_createTime:{
               java.sql.Timestamp typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toTimestamp(value,
                       err-> newTypeConversionError(PROP_NAME_createTime));
               }
               setCreateTime(typedValue);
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
        
            case PROP_ID_extData:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_extData));
               }
               setExtData(typedValue);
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
        
            case PROP_ID_fromPath:{
               onInitProp(propId);
               this._fromPath = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_toPath:{
               onInitProp(propId);
               this._toPath = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_edgeType:{
               onInitProp(propId);
               this._edgeType = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_deltaLayer:{
               onInitProp(propId);
               this._deltaLayer = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_layerPriority:{
               onInitProp(propId);
               this._layerPriority = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_moduleId:{
               onInitProp(propId);
               this._moduleId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_resolved:{
               onInitProp(propId);
               this._resolved = (java.lang.Boolean)value;
               
               break;
            }
        
            case PROP_ID_heuristic:{
               onInitProp(propId);
               this._heuristic = (java.lang.Boolean)value;
               
               break;
            }
        
            case PROP_ID_extractorId:{
               onInitProp(propId);
               this._extractorId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_version:{
               onInitProp(propId);
               this._version = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_createTime:{
               onInitProp(propId);
               this._createTime = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_updateTime:{
               onInitProp(propId);
               this._updateTime = (java.sql.Timestamp)value;
               
               break;
            }
        
            case PROP_ID_extData:{
               onInitProp(propId);
               this._extData = (java.lang.String)value;
               
               break;
            }
        
           default:
              super.orm_internalSet(propId,value);
        }
    }

    
    /**
     * 依赖ID: ID
     */
    public final java.lang.String getId(){
         onPropGet(PROP_ID_id);
         return _id;
    }

    /**
     * 依赖ID: ID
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
     * 源资源路径: FROM_PATH
     */
    public final java.lang.String getFromPath(){
         onPropGet(PROP_ID_fromPath);
         return _fromPath;
    }

    /**
     * 源资源路径: FROM_PATH
     */
    public final void setFromPath(java.lang.String value){
        if(onPropSet(PROP_ID_fromPath,value)){
            this._fromPath = value;
            internalClearRefs(PROP_ID_fromPath);
            
        }
    }
    
    /**
     * 目标资源路径: TO_PATH
     */
    public final java.lang.String getToPath(){
         onPropGet(PROP_ID_toPath);
         return _toPath;
    }

    /**
     * 目标资源路径: TO_PATH
     */
    public final void setToPath(java.lang.String value){
        if(onPropSet(PROP_ID_toPath,value)){
            this._toPath = value;
            internalClearRefs(PROP_ID_toPath);
            
        }
    }
    
    /**
     * 边类型: EDGE_TYPE
     */
    public final java.lang.String getEdgeType(){
         onPropGet(PROP_ID_edgeType);
         return _edgeType;
    }

    /**
     * 边类型: EDGE_TYPE
     */
    public final void setEdgeType(java.lang.String value){
        if(onPropSet(PROP_ID_edgeType,value)){
            this._edgeType = value;
            internalClearRefs(PROP_ID_edgeType);
            
        }
    }
    
    /**
     * Delta层: DELTA_LAYER
     */
    public final java.lang.String getDeltaLayer(){
         onPropGet(PROP_ID_deltaLayer);
         return _deltaLayer;
    }

    /**
     * Delta层: DELTA_LAYER
     */
    public final void setDeltaLayer(java.lang.String value){
        if(onPropSet(PROP_ID_deltaLayer,value)){
            this._deltaLayer = value;
            internalClearRefs(PROP_ID_deltaLayer);
            
        }
    }
    
    /**
     * 层序: LAYER_PRIORITY
     */
    public final java.lang.Integer getLayerPriority(){
         onPropGet(PROP_ID_layerPriority);
         return _layerPriority;
    }

    /**
     * 层序: LAYER_PRIORITY
     */
    public final void setLayerPriority(java.lang.Integer value){
        if(onPropSet(PROP_ID_layerPriority,value)){
            this._layerPriority = value;
            internalClearRefs(PROP_ID_layerPriority);
            
        }
    }
    
    /**
     * 所属模块: MODULE_ID
     */
    public final java.lang.String getModuleId(){
         onPropGet(PROP_ID_moduleId);
         return _moduleId;
    }

    /**
     * 所属模块: MODULE_ID
     */
    public final void setModuleId(java.lang.String value){
        if(onPropSet(PROP_ID_moduleId,value)){
            this._moduleId = value;
            internalClearRefs(PROP_ID_moduleId);
            
        }
    }
    
    /**
     * 是否已解析: RESOLVED
     */
    public final java.lang.Boolean getResolved(){
         onPropGet(PROP_ID_resolved);
         return _resolved;
    }

    /**
     * 是否已解析: RESOLVED
     */
    public final void setResolved(java.lang.Boolean value){
        if(onPropSet(PROP_ID_resolved,value)){
            this._resolved = value;
            internalClearRefs(PROP_ID_resolved);
            
        }
    }
    
    /**
     * 是否启发式: HEURISTIC
     */
    public final java.lang.Boolean getHeuristic(){
         onPropGet(PROP_ID_heuristic);
         return _heuristic;
    }

    /**
     * 是否启发式: HEURISTIC
     */
    public final void setHeuristic(java.lang.Boolean value){
        if(onPropSet(PROP_ID_heuristic,value)){
            this._heuristic = value;
            internalClearRefs(PROP_ID_heuristic);
            
        }
    }
    
    /**
     * 提取器标识: EXTRACTOR_ID
     */
    public final java.lang.String getExtractorId(){
         onPropGet(PROP_ID_extractorId);
         return _extractorId;
    }

    /**
     * 提取器标识: EXTRACTOR_ID
     */
    public final void setExtractorId(java.lang.String value){
        if(onPropSet(PROP_ID_extractorId,value)){
            this._extractorId = value;
            internalClearRefs(PROP_ID_extractorId);
            
        }
    }
    
    /**
     * 版本: VERSION
     */
    public final java.lang.Integer getVersion(){
         onPropGet(PROP_ID_version);
         return _version;
    }

    /**
     * 版本: VERSION
     */
    public final void setVersion(java.lang.Integer value){
        if(onPropSet(PROP_ID_version,value)){
            this._version = value;
            internalClearRefs(PROP_ID_version);
            
        }
    }
    
    /**
     * 创建时间: CREATE_TIME
     */
    public final java.sql.Timestamp getCreateTime(){
         onPropGet(PROP_ID_createTime);
         return _createTime;
    }

    /**
     * 创建时间: CREATE_TIME
     */
    public final void setCreateTime(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_createTime,value)){
            this._createTime = value;
            internalClearRefs(PROP_ID_createTime);
            
        }
    }
    
    /**
     * 更新时间: UPDATE_TIME
     */
    public final java.sql.Timestamp getUpdateTime(){
         onPropGet(PROP_ID_updateTime);
         return _updateTime;
    }

    /**
     * 更新时间: UPDATE_TIME
     */
    public final void setUpdateTime(java.sql.Timestamp value){
        if(onPropSet(PROP_ID_updateTime,value)){
            this._updateTime = value;
            internalClearRefs(PROP_ID_updateTime);
            
        }
    }
    
    /**
     * 扩展数据: EXT_DATA
     */
    public final java.lang.String getExtData(){
         onPropGet(PROP_ID_extData);
         return _extData;
    }

    /**
     * 扩展数据: EXT_DATA
     */
    public final void setExtData(java.lang.String value){
        if(onPropSet(PROP_ID_extData,value)){
            this._extData = value;
            internalClearRefs(PROP_ID_extData);
            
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
       
   private io.nop.orm.component.JsonOrmComponent _extDataComponent;

   private static Map<String,Integer> COMPONENT_PROP_ID_MAP_extDataComponent = new HashMap<>();
   static{
      
         COMPONENT_PROP_ID_MAP_extDataComponent.put(io.nop.orm.component.JsonOrmComponent.PROP_NAME__jsonText,PROP_ID_extData);
      
   }

   public final io.nop.orm.component.JsonOrmComponent getExtDataComponent(){
      if(_extDataComponent == null){
          _extDataComponent = new io.nop.orm.component.JsonOrmComponent();
          _extDataComponent.bindToEntity(this, COMPONENT_PROP_ID_MAP_extDataComponent);
      }
      return _extDataComponent;
   }

}
// resume CPD analysis - CPD-ON
