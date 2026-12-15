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

import io.nop.code.dao.entity.NopCodeDataFlow;

// tell cpd to start ignoring code - CPD-OFF
/**
 *  数据流: nop_code_data_flow
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable","java:S3008","java:S1602","java:S1128","java:S1161",
        "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S115","java:S101","java:S3776"})
public class _NopCodeDataFlow extends DynamicOrmEntity{
    
    /* ID: ID VARCHAR */
    public static final String PROP_NAME_id = "id";
    public static final int PROP_ID_id = 1;
    
    /* 索引ID: INDEX_ID VARCHAR */
    public static final String PROP_NAME_indexId = "indexId";
    public static final int PROP_ID_indexId = 2;
    
    /* 所在符号ID: ENCLOSING_SYMBOL_ID VARCHAR */
    public static final String PROP_NAME_enclosingSymbolId = "enclosingSymbolId";
    public static final int PROP_ID_enclosingSymbolId = 3;
    
    /* 文件ID: FILE_ID VARCHAR */
    public static final String PROP_NAME_fileId = "fileId";
    public static final int PROP_ID_fileId = 4;
    
    /* 变量名: VAR_NAME VARCHAR */
    public static final String PROP_NAME_varName = "varName";
    public static final int PROP_ID_varName = 5;
    
    /* 定义点类型: DEF_SITE_KIND VARCHAR */
    public static final String PROP_NAME_defSiteKind = "defSiteKind";
    public static final int PROP_ID_defSiteKind = 6;
    
    /* 定义点符号ID: DEF_SYMBOL_ID VARCHAR */
    public static final String PROP_NAME_defSymbolId = "defSymbolId";
    public static final int PROP_ID_defSymbolId = 7;
    
    /* 定义行: DEF_LINE INTEGER */
    public static final String PROP_NAME_defLine = "defLine";
    public static final int PROP_ID_defLine = 8;
    
    /* 定义列: DEF_COLUMN INTEGER */
    public static final String PROP_NAME_defColumn = "defColumn";
    public static final int PROP_ID_defColumn = 9;
    
    /* 消费点符号ID: USE_SYMBOL_ID VARCHAR */
    public static final String PROP_NAME_useSymbolId = "useSymbolId";
    public static final int PROP_ID_useSymbolId = 10;
    
    /* 消费行: USE_LINE INTEGER */
    public static final String PROP_NAME_useLine = "useLine";
    public static final int PROP_ID_useLine = 11;
    
    /* 消费列: USE_COLUMN INTEGER */
    public static final String PROP_NAME_useColumn = "useColumn";
    public static final int PROP_ID_useColumn = 12;
    
    /* 流类型: FLOW_KIND VARCHAR */
    public static final String PROP_NAME_flowKind = "flowKind";
    public static final int PROP_ID_flowKind = 13;
    
    /* 来源: PROVENANCE VARCHAR */
    public static final String PROP_NAME_provenance = "provenance";
    public static final int PROP_ID_provenance = 14;
    

    private static int _PROP_ID_BOUND = 15;

    
    /* relation:  */
    public static final String PROP_NAME_index = "index";
    
    /* relation:  */
    public static final String PROP_NAME_file = "file";
    
    /* relation:  */
    public static final String PROP_NAME_enclosingSymbol = "enclosingSymbol";
    

    protected static final List<String> PK_PROP_NAMES = Arrays.asList(PROP_NAME_id);
    protected static final int[] PK_PROP_IDS = new int[]{PROP_ID_id};

    private static final String[] PROP_ID_TO_NAME = new String[15];
    private static final Map<String,Integer> PROP_NAME_TO_ID = new HashMap<>();
    static{
      
          PROP_ID_TO_NAME[PROP_ID_id] = PROP_NAME_id;
          PROP_NAME_TO_ID.put(PROP_NAME_id, PROP_ID_id);
      
          PROP_ID_TO_NAME[PROP_ID_indexId] = PROP_NAME_indexId;
          PROP_NAME_TO_ID.put(PROP_NAME_indexId, PROP_ID_indexId);
      
          PROP_ID_TO_NAME[PROP_ID_enclosingSymbolId] = PROP_NAME_enclosingSymbolId;
          PROP_NAME_TO_ID.put(PROP_NAME_enclosingSymbolId, PROP_ID_enclosingSymbolId);
      
          PROP_ID_TO_NAME[PROP_ID_fileId] = PROP_NAME_fileId;
          PROP_NAME_TO_ID.put(PROP_NAME_fileId, PROP_ID_fileId);
      
          PROP_ID_TO_NAME[PROP_ID_varName] = PROP_NAME_varName;
          PROP_NAME_TO_ID.put(PROP_NAME_varName, PROP_ID_varName);
      
          PROP_ID_TO_NAME[PROP_ID_defSiteKind] = PROP_NAME_defSiteKind;
          PROP_NAME_TO_ID.put(PROP_NAME_defSiteKind, PROP_ID_defSiteKind);
      
          PROP_ID_TO_NAME[PROP_ID_defSymbolId] = PROP_NAME_defSymbolId;
          PROP_NAME_TO_ID.put(PROP_NAME_defSymbolId, PROP_ID_defSymbolId);
      
          PROP_ID_TO_NAME[PROP_ID_defLine] = PROP_NAME_defLine;
          PROP_NAME_TO_ID.put(PROP_NAME_defLine, PROP_ID_defLine);
      
          PROP_ID_TO_NAME[PROP_ID_defColumn] = PROP_NAME_defColumn;
          PROP_NAME_TO_ID.put(PROP_NAME_defColumn, PROP_ID_defColumn);
      
          PROP_ID_TO_NAME[PROP_ID_useSymbolId] = PROP_NAME_useSymbolId;
          PROP_NAME_TO_ID.put(PROP_NAME_useSymbolId, PROP_ID_useSymbolId);
      
          PROP_ID_TO_NAME[PROP_ID_useLine] = PROP_NAME_useLine;
          PROP_NAME_TO_ID.put(PROP_NAME_useLine, PROP_ID_useLine);
      
          PROP_ID_TO_NAME[PROP_ID_useColumn] = PROP_NAME_useColumn;
          PROP_NAME_TO_ID.put(PROP_NAME_useColumn, PROP_ID_useColumn);
      
          PROP_ID_TO_NAME[PROP_ID_flowKind] = PROP_NAME_flowKind;
          PROP_NAME_TO_ID.put(PROP_NAME_flowKind, PROP_ID_flowKind);
      
          PROP_ID_TO_NAME[PROP_ID_provenance] = PROP_NAME_provenance;
          PROP_NAME_TO_ID.put(PROP_NAME_provenance, PROP_ID_provenance);
      
    }

    
    /* ID: ID */
    private java.lang.String _id;
    
    /* 索引ID: INDEX_ID */
    private java.lang.String _indexId;
    
    /* 所在符号ID: ENCLOSING_SYMBOL_ID */
    private java.lang.String _enclosingSymbolId;
    
    /* 文件ID: FILE_ID */
    private java.lang.String _fileId;
    
    /* 变量名: VAR_NAME */
    private java.lang.String _varName;
    
    /* 定义点类型: DEF_SITE_KIND */
    private java.lang.String _defSiteKind;
    
    /* 定义点符号ID: DEF_SYMBOL_ID */
    private java.lang.String _defSymbolId;
    
    /* 定义行: DEF_LINE */
    private java.lang.Integer _defLine;
    
    /* 定义列: DEF_COLUMN */
    private java.lang.Integer _defColumn;
    
    /* 消费点符号ID: USE_SYMBOL_ID */
    private java.lang.String _useSymbolId;
    
    /* 消费行: USE_LINE */
    private java.lang.Integer _useLine;
    
    /* 消费列: USE_COLUMN */
    private java.lang.Integer _useColumn;
    
    /* 流类型: FLOW_KIND */
    private java.lang.String _flowKind;
    
    /* 来源: PROVENANCE */
    private java.lang.String _provenance;
    

    public _NopCodeDataFlow(){
        // for debug
    }

    protected NopCodeDataFlow newInstance(){
        NopCodeDataFlow entity = new NopCodeDataFlow();
        entity.orm_attach(orm_enhancer());
        entity.orm_entityModel(orm_entityModel());
        return entity;
    }

    @Override
    public NopCodeDataFlow cloneInstance() {
        NopCodeDataFlow entity = newInstance();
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
      return "io.nop.code.dao.entity.NopCodeDataFlow";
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
        
            case PROP_ID_enclosingSymbolId:
               return getEnclosingSymbolId();
        
            case PROP_ID_fileId:
               return getFileId();
        
            case PROP_ID_varName:
               return getVarName();
        
            case PROP_ID_defSiteKind:
               return getDefSiteKind();
        
            case PROP_ID_defSymbolId:
               return getDefSymbolId();
        
            case PROP_ID_defLine:
               return getDefLine();
        
            case PROP_ID_defColumn:
               return getDefColumn();
        
            case PROP_ID_useSymbolId:
               return getUseSymbolId();
        
            case PROP_ID_useLine:
               return getUseLine();
        
            case PROP_ID_useColumn:
               return getUseColumn();
        
            case PROP_ID_flowKind:
               return getFlowKind();
        
            case PROP_ID_provenance:
               return getProvenance();
        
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
        
            case PROP_ID_enclosingSymbolId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_enclosingSymbolId));
               }
               setEnclosingSymbolId(typedValue);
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
        
            case PROP_ID_varName:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_varName));
               }
               setVarName(typedValue);
               break;
            }
        
            case PROP_ID_defSiteKind:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_defSiteKind));
               }
               setDefSiteKind(typedValue);
               break;
            }
        
            case PROP_ID_defSymbolId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_defSymbolId));
               }
               setDefSymbolId(typedValue);
               break;
            }
        
            case PROP_ID_defLine:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_defLine));
               }
               setDefLine(typedValue);
               break;
            }
        
            case PROP_ID_defColumn:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_defColumn));
               }
               setDefColumn(typedValue);
               break;
            }
        
            case PROP_ID_useSymbolId:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_useSymbolId));
               }
               setUseSymbolId(typedValue);
               break;
            }
        
            case PROP_ID_useLine:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_useLine));
               }
               setUseLine(typedValue);
               break;
            }
        
            case PROP_ID_useColumn:{
               java.lang.Integer typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toInteger(value,
                       err-> newTypeConversionError(PROP_NAME_useColumn));
               }
               setUseColumn(typedValue);
               break;
            }
        
            case PROP_ID_flowKind:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_flowKind));
               }
               setFlowKind(typedValue);
               break;
            }
        
            case PROP_ID_provenance:{
               java.lang.String typedValue = null;
               if(value != null){
                   typedValue = ConvertHelper.toString(value,
                       err-> newTypeConversionError(PROP_NAME_provenance));
               }
               setProvenance(typedValue);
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
        
            case PROP_ID_enclosingSymbolId:{
               onInitProp(propId);
               this._enclosingSymbolId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_fileId:{
               onInitProp(propId);
               this._fileId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_varName:{
               onInitProp(propId);
               this._varName = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_defSiteKind:{
               onInitProp(propId);
               this._defSiteKind = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_defSymbolId:{
               onInitProp(propId);
               this._defSymbolId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_defLine:{
               onInitProp(propId);
               this._defLine = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_defColumn:{
               onInitProp(propId);
               this._defColumn = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_useSymbolId:{
               onInitProp(propId);
               this._useSymbolId = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_useLine:{
               onInitProp(propId);
               this._useLine = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_useColumn:{
               onInitProp(propId);
               this._useColumn = (java.lang.Integer)value;
               
               break;
            }
        
            case PROP_ID_flowKind:{
               onInitProp(propId);
               this._flowKind = (java.lang.String)value;
               
               break;
            }
        
            case PROP_ID_provenance:{
               onInitProp(propId);
               this._provenance = (java.lang.String)value;
               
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
     * 所在符号ID: ENCLOSING_SYMBOL_ID
     */
    public final java.lang.String getEnclosingSymbolId(){
         onPropGet(PROP_ID_enclosingSymbolId);
         return _enclosingSymbolId;
    }

    /**
     * 所在符号ID: ENCLOSING_SYMBOL_ID
     */
    public final void setEnclosingSymbolId(java.lang.String value){
        if(onPropSet(PROP_ID_enclosingSymbolId,value)){
            this._enclosingSymbolId = value;
            internalClearRefs(PROP_ID_enclosingSymbolId);
            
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
     * 变量名: VAR_NAME
     */
    public final java.lang.String getVarName(){
         onPropGet(PROP_ID_varName);
         return _varName;
    }

    /**
     * 变量名: VAR_NAME
     */
    public final void setVarName(java.lang.String value){
        if(onPropSet(PROP_ID_varName,value)){
            this._varName = value;
            internalClearRefs(PROP_ID_varName);
            
        }
    }
    
    /**
     * 定义点类型: DEF_SITE_KIND
     */
    public final java.lang.String getDefSiteKind(){
         onPropGet(PROP_ID_defSiteKind);
         return _defSiteKind;
    }

    /**
     * 定义点类型: DEF_SITE_KIND
     */
    public final void setDefSiteKind(java.lang.String value){
        if(onPropSet(PROP_ID_defSiteKind,value)){
            this._defSiteKind = value;
            internalClearRefs(PROP_ID_defSiteKind);
            
        }
    }
    
    /**
     * 定义点符号ID: DEF_SYMBOL_ID
     */
    public final java.lang.String getDefSymbolId(){
         onPropGet(PROP_ID_defSymbolId);
         return _defSymbolId;
    }

    /**
     * 定义点符号ID: DEF_SYMBOL_ID
     */
    public final void setDefSymbolId(java.lang.String value){
        if(onPropSet(PROP_ID_defSymbolId,value)){
            this._defSymbolId = value;
            internalClearRefs(PROP_ID_defSymbolId);
            
        }
    }
    
    /**
     * 定义行: DEF_LINE
     */
    public final java.lang.Integer getDefLine(){
         onPropGet(PROP_ID_defLine);
         return _defLine;
    }

    /**
     * 定义行: DEF_LINE
     */
    public final void setDefLine(java.lang.Integer value){
        if(onPropSet(PROP_ID_defLine,value)){
            this._defLine = value;
            internalClearRefs(PROP_ID_defLine);
            
        }
    }
    
    /**
     * 定义列: DEF_COLUMN
     */
    public final java.lang.Integer getDefColumn(){
         onPropGet(PROP_ID_defColumn);
         return _defColumn;
    }

    /**
     * 定义列: DEF_COLUMN
     */
    public final void setDefColumn(java.lang.Integer value){
        if(onPropSet(PROP_ID_defColumn,value)){
            this._defColumn = value;
            internalClearRefs(PROP_ID_defColumn);
            
        }
    }
    
    /**
     * 消费点符号ID: USE_SYMBOL_ID
     */
    public final java.lang.String getUseSymbolId(){
         onPropGet(PROP_ID_useSymbolId);
         return _useSymbolId;
    }

    /**
     * 消费点符号ID: USE_SYMBOL_ID
     */
    public final void setUseSymbolId(java.lang.String value){
        if(onPropSet(PROP_ID_useSymbolId,value)){
            this._useSymbolId = value;
            internalClearRefs(PROP_ID_useSymbolId);
            
        }
    }
    
    /**
     * 消费行: USE_LINE
     */
    public final java.lang.Integer getUseLine(){
         onPropGet(PROP_ID_useLine);
         return _useLine;
    }

    /**
     * 消费行: USE_LINE
     */
    public final void setUseLine(java.lang.Integer value){
        if(onPropSet(PROP_ID_useLine,value)){
            this._useLine = value;
            internalClearRefs(PROP_ID_useLine);
            
        }
    }
    
    /**
     * 消费列: USE_COLUMN
     */
    public final java.lang.Integer getUseColumn(){
         onPropGet(PROP_ID_useColumn);
         return _useColumn;
    }

    /**
     * 消费列: USE_COLUMN
     */
    public final void setUseColumn(java.lang.Integer value){
        if(onPropSet(PROP_ID_useColumn,value)){
            this._useColumn = value;
            internalClearRefs(PROP_ID_useColumn);
            
        }
    }
    
    /**
     * 流类型: FLOW_KIND
     */
    public final java.lang.String getFlowKind(){
         onPropGet(PROP_ID_flowKind);
         return _flowKind;
    }

    /**
     * 流类型: FLOW_KIND
     */
    public final void setFlowKind(java.lang.String value){
        if(onPropSet(PROP_ID_flowKind,value)){
            this._flowKind = value;
            internalClearRefs(PROP_ID_flowKind);
            
        }
    }
    
    /**
     * 来源: PROVENANCE
     */
    public final java.lang.String getProvenance(){
         onPropGet(PROP_ID_provenance);
         return _provenance;
    }

    /**
     * 来源: PROVENANCE
     */
    public final void setProvenance(java.lang.String value){
        if(onPropSet(PROP_ID_provenance,value)){
            this._provenance = value;
            internalClearRefs(PROP_ID_provenance);
            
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
       
    /**
     * 
     */
    public final io.nop.code.dao.entity.NopCodeSymbol getEnclosingSymbol(){
       return (io.nop.code.dao.entity.NopCodeSymbol)internalGetRefEntity(PROP_NAME_enclosingSymbol);
    }

    public final void setEnclosingSymbol(io.nop.code.dao.entity.NopCodeSymbol refEntity){
   
           if(refEntity == null){
           
                   this.setEnclosingSymbolId(null);
               
           }else{
           internalSetRefEntity(PROP_NAME_enclosingSymbol, refEntity,()->{
           
                           this.setEnclosingSymbolId(refEntity.getId());
                       
           });
           }
       
    }
       
}
// resume CPD analysis - CPD-ON
