package io.nop.dao.dialect.model._gen;

import io.nop.commons.collections.KeyedList; //NOPMD NOSONAR - suppressed UnusedImports - Used for List Prop
import io.nop.core.lang.json.IJsonHandler;
import io.nop.dao.dialect.model.DialectFeatures;
import io.nop.commons.util.ClassHelper;



// tell cpd to start ignoring code - CPD-OFF
/**
 * generate from /nop/schema/orm/dialect.xdef <p>
 * WI12（plan 38 交付⑤）：supportValuesTableSource = FROM (VALUES …) 表源能力位。缺省 false = 编译含 VALUES 表源的查询时编译期报错（feature=valuesTableSource）。h2(+h2gis)/postgresql(+postgis+duckdb)/mssql 配置 true [文档]；mysql 族/oracle 族/db2/dm/tdengine 不配置（响亮或未取证）。
 */
@SuppressWarnings({"PMD.UselessOverridingMethod","PMD.UnusedLocalVariable",
    "PMD.UnnecessaryFullyQualifiedName","PMD.EmptyControlStatement","java:S116","java:S101","java:S1128","java:S1161"})
public abstract class _DialectFeatures extends io.nop.core.resource.component.AbstractComponentModel {
    
    /**
     *  
     * xml name: alterColumnRequiresFullDefinition
     * 
     */
    private java.lang.Boolean _alterColumnRequiresFullDefinition ;
    
    /**
     *  
     * xml name: supportBatchUpdate
     * 
     */
    private java.lang.Boolean _supportBatchUpdate ;
    
    /**
     *  
     * xml name: supportBatchUpdateCount
     * 
     */
    private java.lang.Boolean _supportBatchUpdateCount ;
    
    /**
     *  
     * xml name: supportCube
     * 
     */
    private java.lang.Boolean _supportCube ;
    
    /**
     *  
     * xml name: supportDdlTransaction
     * 
     */
    private java.lang.Boolean _supportDdlTransaction ;
    
    /**
     *  
     * xml name: supportDeleteFromJoin
     * 
     */
    private java.lang.Boolean _supportDeleteFromJoin ;
    
    /**
     *  
     * xml name: supportDeleteTableAlias
     * 
     */
    private java.lang.Boolean _supportDeleteTableAlias ;
    
    /**
     *  
     * xml name: supportExecuteLargeUpdate
     * 
     */
    private java.lang.Boolean _supportExecuteLargeUpdate ;
    
    /**
     *  
     * xml name: supportFullJoin
     * 
     */
    private java.lang.Boolean _supportFullJoin ;
    
    /**
     *  
     * xml name: supportILike
     * 
     */
    private java.lang.Boolean _supportILike ;
    
    /**
     *  
     * xml name: supportLargeMaxRows
     * 
     */
    private java.lang.Boolean _supportLargeMaxRows ;
    
    /**
     *  
     * xml name: supportLateral
     * 
     */
    private java.lang.Boolean _supportLateral ;
    
    /**
     *  
     * xml name: supportNullsFirst
     * 
     */
    private java.lang.Boolean _supportNullsFirst ;
    
    /**
     *  
     * xml name: supportOutputForUpdate
     * 
     */
    private java.lang.Boolean _supportOutputForUpdate ;
    
    /**
     *  
     * xml name: supportQueryTimeout
     * 
     */
    private java.lang.Boolean _supportQueryTimeout ;
    
    /**
     *  
     * xml name: supportReturningForDelete
     * 
     */
    private java.lang.Boolean _supportReturningForDelete ;
    
    /**
     *  
     * xml name: supportReturningForInsert
     * 
     */
    private java.lang.Boolean _supportReturningForInsert ;
    
    /**
     *  
     * xml name: supportReturningForUpdate
     * 
     */
    private java.lang.Boolean _supportReturningForUpdate ;
    
    /**
     *  
     * xml name: supportRightJoin
     * 
     */
    private java.lang.Boolean _supportRightJoin ;
    
    /**
     *  
     * xml name: supportRollup
     * 
     */
    private java.lang.Boolean _supportRollup ;
    
    /**
     *  
     * xml name: supportRowValueConstructor
     * 
     */
    private java.lang.Boolean _supportRowValueConstructor ;
    
    /**
     *  
     * xml name: supportSavePoint
     * 
     */
    private java.lang.Boolean _supportSavePoint ;
    
    /**
     *  
     * xml name: supportSequence
     * 
     */
    private java.lang.Boolean _supportSequence ;
    
    /**
     *  
     * xml name: supportSomeSubQuery
     * 
     */
    private java.lang.Boolean _supportSomeSubQuery ;
    
    /**
     *  
     * xml name: supportTransaction
     * 
     */
    private java.lang.Boolean _supportTransaction ;
    
    /**
     *  
     * xml name: supportTruncateTable
     * 
     */
    private java.lang.Boolean _supportTruncateTable ;
    
    /**
     *  
     * xml name: supportUpdateFromJoin
     * 
     */
    private java.lang.Boolean _supportUpdateFromJoin ;
    
    /**
     *  
     * xml name: supportUpdateTableAlias
     * 
     */
    private java.lang.Boolean _supportUpdateTableAlias ;
    
    /**
     *  
     * xml name: supportUpsert
     * 
     */
    private java.lang.Boolean _supportUpsert ;
    
    /**
     *  
     * xml name: supportValuesTableSource
     * 
     */
    private java.lang.Boolean _supportValuesTableSource ;
    
    /**
     *  
     * xml name: supportWindowFrameGroups
     * 
     */
    private java.lang.Boolean _supportWindowFrameGroups ;
    
    /**
     *  
     * xml name: supportWindowFrameRange
     * 
     */
    private java.lang.Boolean _supportWindowFrameRange ;
    
    /**
     *  
     * xml name: supportWindowFrameRows
     * 
     */
    private java.lang.Boolean _supportWindowFrameRows ;
    
    /**
     *  
     * xml name: supportWithAsClause
     * 
     */
    private java.lang.Boolean _supportWithAsClause ;
    
    /**
     *  
     * xml name: useAsInFrom
     * 
     */
    private java.lang.Boolean _useAsInFrom ;
    
    /**
     *  
     * xml name: useGetStringForDate
     * 
     */
    private java.lang.Boolean _useGetStringForDate ;
    
    /**
     * 
     * xml name: alterColumnRequiresFullDefinition
     *  
     */
    
    public java.lang.Boolean getAlterColumnRequiresFullDefinition(){
      return _alterColumnRequiresFullDefinition;
    }

    
    public void setAlterColumnRequiresFullDefinition(java.lang.Boolean value){
        checkAllowChange();
        
        this._alterColumnRequiresFullDefinition = value;
           
    }

    
    /**
     * 
     * xml name: supportBatchUpdate
     *  
     */
    
    public java.lang.Boolean getSupportBatchUpdate(){
      return _supportBatchUpdate;
    }

    
    public void setSupportBatchUpdate(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportBatchUpdate = value;
           
    }

    
    /**
     * 
     * xml name: supportBatchUpdateCount
     *  
     */
    
    public java.lang.Boolean getSupportBatchUpdateCount(){
      return _supportBatchUpdateCount;
    }

    
    public void setSupportBatchUpdateCount(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportBatchUpdateCount = value;
           
    }

    
    /**
     * 
     * xml name: supportCube
     *  
     */
    
    public java.lang.Boolean getSupportCube(){
      return _supportCube;
    }

    
    public void setSupportCube(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportCube = value;
           
    }

    
    /**
     * 
     * xml name: supportDdlTransaction
     *  
     */
    
    public java.lang.Boolean getSupportDdlTransaction(){
      return _supportDdlTransaction;
    }

    
    public void setSupportDdlTransaction(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportDdlTransaction = value;
           
    }

    
    /**
     * 
     * xml name: supportDeleteFromJoin
     *  
     */
    
    public java.lang.Boolean getSupportDeleteFromJoin(){
      return _supportDeleteFromJoin;
    }

    
    public void setSupportDeleteFromJoin(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportDeleteFromJoin = value;
           
    }

    
    /**
     * 
     * xml name: supportDeleteTableAlias
     *  
     */
    
    public java.lang.Boolean getSupportDeleteTableAlias(){
      return _supportDeleteTableAlias;
    }

    
    public void setSupportDeleteTableAlias(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportDeleteTableAlias = value;
           
    }

    
    /**
     * 
     * xml name: supportExecuteLargeUpdate
     *  
     */
    
    public java.lang.Boolean getSupportExecuteLargeUpdate(){
      return _supportExecuteLargeUpdate;
    }

    
    public void setSupportExecuteLargeUpdate(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportExecuteLargeUpdate = value;
           
    }

    
    /**
     * 
     * xml name: supportFullJoin
     *  
     */
    
    public java.lang.Boolean getSupportFullJoin(){
      return _supportFullJoin;
    }

    
    public void setSupportFullJoin(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportFullJoin = value;
           
    }

    
    /**
     * 
     * xml name: supportILike
     *  
     */
    
    public java.lang.Boolean getSupportILike(){
      return _supportILike;
    }

    
    public void setSupportILike(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportILike = value;
           
    }

    
    /**
     * 
     * xml name: supportLargeMaxRows
     *  
     */
    
    public java.lang.Boolean getSupportLargeMaxRows(){
      return _supportLargeMaxRows;
    }

    
    public void setSupportLargeMaxRows(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportLargeMaxRows = value;
           
    }

    
    /**
     * 
     * xml name: supportLateral
     *  
     */
    
    public java.lang.Boolean getSupportLateral(){
      return _supportLateral;
    }

    
    public void setSupportLateral(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportLateral = value;
           
    }

    
    /**
     * 
     * xml name: supportNullsFirst
     *  
     */
    
    public java.lang.Boolean getSupportNullsFirst(){
      return _supportNullsFirst;
    }

    
    public void setSupportNullsFirst(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportNullsFirst = value;
           
    }

    
    /**
     * 
     * xml name: supportOutputForUpdate
     *  
     */
    
    public java.lang.Boolean getSupportOutputForUpdate(){
      return _supportOutputForUpdate;
    }

    
    public void setSupportOutputForUpdate(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportOutputForUpdate = value;
           
    }

    
    /**
     * 
     * xml name: supportQueryTimeout
     *  
     */
    
    public java.lang.Boolean getSupportQueryTimeout(){
      return _supportQueryTimeout;
    }

    
    public void setSupportQueryTimeout(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportQueryTimeout = value;
           
    }

    
    /**
     * 
     * xml name: supportReturningForDelete
     *  
     */
    
    public java.lang.Boolean getSupportReturningForDelete(){
      return _supportReturningForDelete;
    }

    
    public void setSupportReturningForDelete(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportReturningForDelete = value;
           
    }

    
    /**
     * 
     * xml name: supportReturningForInsert
     *  
     */
    
    public java.lang.Boolean getSupportReturningForInsert(){
      return _supportReturningForInsert;
    }

    
    public void setSupportReturningForInsert(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportReturningForInsert = value;
           
    }

    
    /**
     * 
     * xml name: supportReturningForUpdate
     *  
     */
    
    public java.lang.Boolean getSupportReturningForUpdate(){
      return _supportReturningForUpdate;
    }

    
    public void setSupportReturningForUpdate(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportReturningForUpdate = value;
           
    }

    
    /**
     * 
     * xml name: supportRightJoin
     *  
     */
    
    public java.lang.Boolean getSupportRightJoin(){
      return _supportRightJoin;
    }

    
    public void setSupportRightJoin(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportRightJoin = value;
           
    }

    
    /**
     * 
     * xml name: supportRollup
     *  
     */
    
    public java.lang.Boolean getSupportRollup(){
      return _supportRollup;
    }

    
    public void setSupportRollup(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportRollup = value;
           
    }

    
    /**
     * 
     * xml name: supportRowValueConstructor
     *  
     */
    
    public java.lang.Boolean getSupportRowValueConstructor(){
      return _supportRowValueConstructor;
    }

    
    public void setSupportRowValueConstructor(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportRowValueConstructor = value;
           
    }

    
    /**
     * 
     * xml name: supportSavePoint
     *  
     */
    
    public java.lang.Boolean getSupportSavePoint(){
      return _supportSavePoint;
    }

    
    public void setSupportSavePoint(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportSavePoint = value;
           
    }

    
    /**
     * 
     * xml name: supportSequence
     *  
     */
    
    public java.lang.Boolean getSupportSequence(){
      return _supportSequence;
    }

    
    public void setSupportSequence(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportSequence = value;
           
    }

    
    /**
     * 
     * xml name: supportSomeSubQuery
     *  
     */
    
    public java.lang.Boolean getSupportSomeSubQuery(){
      return _supportSomeSubQuery;
    }

    
    public void setSupportSomeSubQuery(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportSomeSubQuery = value;
           
    }

    
    /**
     * 
     * xml name: supportTransaction
     *  
     */
    
    public java.lang.Boolean getSupportTransaction(){
      return _supportTransaction;
    }

    
    public void setSupportTransaction(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportTransaction = value;
           
    }

    
    /**
     * 
     * xml name: supportTruncateTable
     *  
     */
    
    public java.lang.Boolean getSupportTruncateTable(){
      return _supportTruncateTable;
    }

    
    public void setSupportTruncateTable(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportTruncateTable = value;
           
    }

    
    /**
     * 
     * xml name: supportUpdateFromJoin
     *  
     */
    
    public java.lang.Boolean getSupportUpdateFromJoin(){
      return _supportUpdateFromJoin;
    }

    
    public void setSupportUpdateFromJoin(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportUpdateFromJoin = value;
           
    }

    
    /**
     * 
     * xml name: supportUpdateTableAlias
     *  
     */
    
    public java.lang.Boolean getSupportUpdateTableAlias(){
      return _supportUpdateTableAlias;
    }

    
    public void setSupportUpdateTableAlias(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportUpdateTableAlias = value;
           
    }

    
    /**
     * 
     * xml name: supportUpsert
     *  
     */
    
    public java.lang.Boolean getSupportUpsert(){
      return _supportUpsert;
    }

    
    public void setSupportUpsert(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportUpsert = value;
           
    }

    
    /**
     * 
     * xml name: supportValuesTableSource
     *  
     */
    
    public java.lang.Boolean getSupportValuesTableSource(){
      return _supportValuesTableSource;
    }

    
    public void setSupportValuesTableSource(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportValuesTableSource = value;
           
    }

    
    /**
     * 
     * xml name: supportWindowFrameGroups
     *  
     */
    
    public java.lang.Boolean getSupportWindowFrameGroups(){
      return _supportWindowFrameGroups;
    }

    
    public void setSupportWindowFrameGroups(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportWindowFrameGroups = value;
           
    }

    
    /**
     * 
     * xml name: supportWindowFrameRange
     *  
     */
    
    public java.lang.Boolean getSupportWindowFrameRange(){
      return _supportWindowFrameRange;
    }

    
    public void setSupportWindowFrameRange(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportWindowFrameRange = value;
           
    }

    
    /**
     * 
     * xml name: supportWindowFrameRows
     *  
     */
    
    public java.lang.Boolean getSupportWindowFrameRows(){
      return _supportWindowFrameRows;
    }

    
    public void setSupportWindowFrameRows(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportWindowFrameRows = value;
           
    }

    
    /**
     * 
     * xml name: supportWithAsClause
     *  
     */
    
    public java.lang.Boolean getSupportWithAsClause(){
      return _supportWithAsClause;
    }

    
    public void setSupportWithAsClause(java.lang.Boolean value){
        checkAllowChange();
        
        this._supportWithAsClause = value;
           
    }

    
    /**
     * 
     * xml name: useAsInFrom
     *  
     */
    
    public java.lang.Boolean getUseAsInFrom(){
      return _useAsInFrom;
    }

    
    public void setUseAsInFrom(java.lang.Boolean value){
        checkAllowChange();
        
        this._useAsInFrom = value;
           
    }

    
    /**
     * 
     * xml name: useGetStringForDate
     *  
     */
    
    public java.lang.Boolean getUseGetStringForDate(){
      return _useGetStringForDate;
    }

    
    public void setUseGetStringForDate(java.lang.Boolean value){
        checkAllowChange();
        
        this._useGetStringForDate = value;
           
    }

    

    @Override
    public void freeze(boolean cascade){
        if(frozen()) return;
        super.freeze(cascade);

        if(cascade){ //NOPMD - suppressed EmptyControlStatement - Auto Gen Code
        
        }
    }

    @Override
    protected void outputJson(IJsonHandler out){
        super.outputJson(out);
        
        out.putNotNull("alterColumnRequiresFullDefinition",this.getAlterColumnRequiresFullDefinition());
        out.putNotNull("supportBatchUpdate",this.getSupportBatchUpdate());
        out.putNotNull("supportBatchUpdateCount",this.getSupportBatchUpdateCount());
        out.putNotNull("supportCube",this.getSupportCube());
        out.putNotNull("supportDdlTransaction",this.getSupportDdlTransaction());
        out.putNotNull("supportDeleteFromJoin",this.getSupportDeleteFromJoin());
        out.putNotNull("supportDeleteTableAlias",this.getSupportDeleteTableAlias());
        out.putNotNull("supportExecuteLargeUpdate",this.getSupportExecuteLargeUpdate());
        out.putNotNull("supportFullJoin",this.getSupportFullJoin());
        out.putNotNull("supportILike",this.getSupportILike());
        out.putNotNull("supportLargeMaxRows",this.getSupportLargeMaxRows());
        out.putNotNull("supportLateral",this.getSupportLateral());
        out.putNotNull("supportNullsFirst",this.getSupportNullsFirst());
        out.putNotNull("supportOutputForUpdate",this.getSupportOutputForUpdate());
        out.putNotNull("supportQueryTimeout",this.getSupportQueryTimeout());
        out.putNotNull("supportReturningForDelete",this.getSupportReturningForDelete());
        out.putNotNull("supportReturningForInsert",this.getSupportReturningForInsert());
        out.putNotNull("supportReturningForUpdate",this.getSupportReturningForUpdate());
        out.putNotNull("supportRightJoin",this.getSupportRightJoin());
        out.putNotNull("supportRollup",this.getSupportRollup());
        out.putNotNull("supportRowValueConstructor",this.getSupportRowValueConstructor());
        out.putNotNull("supportSavePoint",this.getSupportSavePoint());
        out.putNotNull("supportSequence",this.getSupportSequence());
        out.putNotNull("supportSomeSubQuery",this.getSupportSomeSubQuery());
        out.putNotNull("supportTransaction",this.getSupportTransaction());
        out.putNotNull("supportTruncateTable",this.getSupportTruncateTable());
        out.putNotNull("supportUpdateFromJoin",this.getSupportUpdateFromJoin());
        out.putNotNull("supportUpdateTableAlias",this.getSupportUpdateTableAlias());
        out.putNotNull("supportUpsert",this.getSupportUpsert());
        out.putNotNull("supportValuesTableSource",this.getSupportValuesTableSource());
        out.putNotNull("supportWindowFrameGroups",this.getSupportWindowFrameGroups());
        out.putNotNull("supportWindowFrameRange",this.getSupportWindowFrameRange());
        out.putNotNull("supportWindowFrameRows",this.getSupportWindowFrameRows());
        out.putNotNull("supportWithAsClause",this.getSupportWithAsClause());
        out.putNotNull("useAsInFrom",this.getUseAsInFrom());
        out.putNotNull("useGetStringForDate",this.getUseGetStringForDate());
    }

    public DialectFeatures cloneInstance(){
        DialectFeatures instance = newInstance();
        this.copyTo(instance);
        return instance;
    }

    protected void copyTo(DialectFeatures instance){
        super.copyTo(instance);
        
        instance.setAlterColumnRequiresFullDefinition(this.getAlterColumnRequiresFullDefinition());
        instance.setSupportBatchUpdate(this.getSupportBatchUpdate());
        instance.setSupportBatchUpdateCount(this.getSupportBatchUpdateCount());
        instance.setSupportCube(this.getSupportCube());
        instance.setSupportDdlTransaction(this.getSupportDdlTransaction());
        instance.setSupportDeleteFromJoin(this.getSupportDeleteFromJoin());
        instance.setSupportDeleteTableAlias(this.getSupportDeleteTableAlias());
        instance.setSupportExecuteLargeUpdate(this.getSupportExecuteLargeUpdate());
        instance.setSupportFullJoin(this.getSupportFullJoin());
        instance.setSupportILike(this.getSupportILike());
        instance.setSupportLargeMaxRows(this.getSupportLargeMaxRows());
        instance.setSupportLateral(this.getSupportLateral());
        instance.setSupportNullsFirst(this.getSupportNullsFirst());
        instance.setSupportOutputForUpdate(this.getSupportOutputForUpdate());
        instance.setSupportQueryTimeout(this.getSupportQueryTimeout());
        instance.setSupportReturningForDelete(this.getSupportReturningForDelete());
        instance.setSupportReturningForInsert(this.getSupportReturningForInsert());
        instance.setSupportReturningForUpdate(this.getSupportReturningForUpdate());
        instance.setSupportRightJoin(this.getSupportRightJoin());
        instance.setSupportRollup(this.getSupportRollup());
        instance.setSupportRowValueConstructor(this.getSupportRowValueConstructor());
        instance.setSupportSavePoint(this.getSupportSavePoint());
        instance.setSupportSequence(this.getSupportSequence());
        instance.setSupportSomeSubQuery(this.getSupportSomeSubQuery());
        instance.setSupportTransaction(this.getSupportTransaction());
        instance.setSupportTruncateTable(this.getSupportTruncateTable());
        instance.setSupportUpdateFromJoin(this.getSupportUpdateFromJoin());
        instance.setSupportUpdateTableAlias(this.getSupportUpdateTableAlias());
        instance.setSupportUpsert(this.getSupportUpsert());
        instance.setSupportValuesTableSource(this.getSupportValuesTableSource());
        instance.setSupportWindowFrameGroups(this.getSupportWindowFrameGroups());
        instance.setSupportWindowFrameRange(this.getSupportWindowFrameRange());
        instance.setSupportWindowFrameRows(this.getSupportWindowFrameRows());
        instance.setSupportWithAsClause(this.getSupportWithAsClause());
        instance.setUseAsInFrom(this.getUseAsInFrom());
        instance.setUseGetStringForDate(this.getUseGetStringForDate());
    }

    protected DialectFeatures newInstance(){
        return (DialectFeatures) ClassHelper.newInstance(getClass());
    }
}
 // resume CPD analysis - CPD-ON
