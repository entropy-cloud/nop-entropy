//__XGEN_FORCE_OVERRIDE__
    package io.nop.code.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    
    import java.util.Map;

    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopResourceDependencyOutputBean {

    
        private String _id;

    
        @PropMeta(propId=1)
    
        public String getId(){
            return _id;
        }

        public void setId(String value){
            this._id = value;
        }


        private String _indexId;

    
        @PropMeta(propId=2)
    
        public String getIndexId(){
            return _indexId;
        }

        public void setIndexId(String value){
            this._indexId = value;
        }


        private String _fromPath;

    
        @PropMeta(propId=3)
    
        public String getFromPath(){
            return _fromPath;
        }

        public void setFromPath(String value){
            this._fromPath = value;
        }


        private String _toPath;

    
        @PropMeta(propId=4)
    
        public String getToPath(){
            return _toPath;
        }

        public void setToPath(String value){
            this._toPath = value;
        }


        private String _edgeType;

    
        @PropMeta(propId=5)
    
        public String getEdgeType(){
            return _edgeType;
        }

        public void setEdgeType(String value){
            this._edgeType = value;
        }


        private String _edgeType_label;

    
        public String getEdgeType_label(){
            return _edgeType_label;
        }

        public void setEdgeType_label(String value){
            this._edgeType_label = value;
        }


        private String _deltaLayer;

    
        @PropMeta(propId=6)
    
        public String getDeltaLayer(){
            return _deltaLayer;
        }

        public void setDeltaLayer(String value){
            this._deltaLayer = value;
        }


        private Integer _layerPriority;

    
        @PropMeta(propId=7)
    
        public Integer getLayerPriority(){
            return _layerPriority;
        }

        public void setLayerPriority(Integer value){
            this._layerPriority = value;
        }


        private String _moduleId;

    
        @PropMeta(propId=8)
    
        public String getModuleId(){
            return _moduleId;
        }

        public void setModuleId(String value){
            this._moduleId = value;
        }


        private Boolean _resolved;

    
        @PropMeta(propId=9)
    
        public Boolean getResolved(){
            return _resolved;
        }

        public void setResolved(Boolean value){
            this._resolved = value;
        }


        private Boolean _heuristic;

    
        @PropMeta(propId=10)
    
        public Boolean getHeuristic(){
            return _heuristic;
        }

        public void setHeuristic(Boolean value){
            this._heuristic = value;
        }


        private String _extractorId;

    
        @PropMeta(propId=11)
    
        public String getExtractorId(){
            return _extractorId;
        }

        public void setExtractorId(String value){
            this._extractorId = value;
        }


        private Integer _version;

    
        @PropMeta(propId=12)
    
        public Integer getVersion(){
            return _version;
        }

        public void setVersion(Integer value){
            this._version = value;
        }


        private java.sql.Timestamp _createTime;

    
        @PropMeta(propId=13)
    
        public java.sql.Timestamp getCreateTime(){
            return _createTime;
        }

        public void setCreateTime(java.sql.Timestamp value){
            this._createTime = value;
        }


        private java.sql.Timestamp _updateTime;

    
        @PropMeta(propId=14)
    
        public java.sql.Timestamp getUpdateTime(){
            return _updateTime;
        }

        public void setUpdateTime(java.sql.Timestamp value){
            this._updateTime = value;
        }


        private String _extData;

    
        @PropMeta(propId=15)
    
        public String getExtData(){
            return _extData;
        }

        public void setExtData(String value){
            this._extData = value;
        }


        private Map<String,Object> _index;

        public Map<String,Object> getIndex(){
            return _index;
        }

        public void setIndex(Map<String,Object> value){
            this._index = value;
        }


    }
