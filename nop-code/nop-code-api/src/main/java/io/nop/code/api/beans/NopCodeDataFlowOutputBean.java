//__XGEN_FORCE_OVERRIDE__
    package io.nop.code.api.beans;

    import com.fasterxml.jackson.annotation.JsonInclude;
    import io.nop.api.core.annotations.data.DataBean;
    import io.nop.api.core.annotations.meta.PropMeta;
    
    import java.util.Map;

    @DataBean
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @SuppressWarnings({"PMD","java:S116","java:S115"})
    public class NopCodeDataFlowOutputBean {

    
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


        private String _enclosingSymbolId;

    
        @PropMeta(propId=3)
    
        public String getEnclosingSymbolId(){
            return _enclosingSymbolId;
        }

        public void setEnclosingSymbolId(String value){
            this._enclosingSymbolId = value;
        }


        private String _fileId;

    
        @PropMeta(propId=4)
    
        public String getFileId(){
            return _fileId;
        }

        public void setFileId(String value){
            this._fileId = value;
        }


        private String _varName;

    
        @PropMeta(propId=5)
    
        public String getVarName(){
            return _varName;
        }

        public void setVarName(String value){
            this._varName = value;
        }


        private String _defSiteKind;

    
        @PropMeta(propId=6)
    
        public String getDefSiteKind(){
            return _defSiteKind;
        }

        public void setDefSiteKind(String value){
            this._defSiteKind = value;
        }


        private String _defSiteKind_label;

    
        public String getDefSiteKind_label(){
            return _defSiteKind_label;
        }

        public void setDefSiteKind_label(String value){
            this._defSiteKind_label = value;
        }


        private String _defSymbolId;

    
        @PropMeta(propId=7)
    
        public String getDefSymbolId(){
            return _defSymbolId;
        }

        public void setDefSymbolId(String value){
            this._defSymbolId = value;
        }


        private Integer _defLine;

    
        @PropMeta(propId=8)
    
        public Integer getDefLine(){
            return _defLine;
        }

        public void setDefLine(Integer value){
            this._defLine = value;
        }


        private Integer _defColumn;

    
        @PropMeta(propId=9)
    
        public Integer getDefColumn(){
            return _defColumn;
        }

        public void setDefColumn(Integer value){
            this._defColumn = value;
        }


        private String _useSymbolId;

    
        @PropMeta(propId=10)
    
        public String getUseSymbolId(){
            return _useSymbolId;
        }

        public void setUseSymbolId(String value){
            this._useSymbolId = value;
        }


        private Integer _useLine;

    
        @PropMeta(propId=11)
    
        public Integer getUseLine(){
            return _useLine;
        }

        public void setUseLine(Integer value){
            this._useLine = value;
        }


        private Integer _useColumn;

    
        @PropMeta(propId=12)
    
        public Integer getUseColumn(){
            return _useColumn;
        }

        public void setUseColumn(Integer value){
            this._useColumn = value;
        }


        private String _flowKind;

    
        @PropMeta(propId=13)
    
        public String getFlowKind(){
            return _flowKind;
        }

        public void setFlowKind(String value){
            this._flowKind = value;
        }


        private String _flowKind_label;

    
        public String getFlowKind_label(){
            return _flowKind_label;
        }

        public void setFlowKind_label(String value){
            this._flowKind_label = value;
        }


        private String _provenance;

    
        @PropMeta(propId=14)
    
        public String getProvenance(){
            return _provenance;
        }

        public void setProvenance(String value){
            this._provenance = value;
        }


        private Map<String,Object> _index;

        public Map<String,Object> getIndex(){
            return _index;
        }

        public void setIndex(Map<String,Object> value){
            this._index = value;
        }


        private Map<String,Object> _file;

        public Map<String,Object> getFile(){
            return _file;
        }

        public void setFile(Map<String,Object> value){
            this._file = value;
        }


        private Map<String,Object> _enclosingSymbol;

        public Map<String,Object> getEnclosingSymbol(){
            return _enclosingSymbol;
        }

        public void setEnclosingSymbol(Map<String,Object> value){
            this._enclosingSymbol = value;
        }


    }
