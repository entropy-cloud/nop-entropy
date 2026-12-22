package io.nop.db.migration.entity._gen;

import io.nop.orm.support.OrmCompositePk;
import io.nop.db.migration.entity.NopDbMigrationChange;

/**
 * 用于生成复合主键的帮助类
 */
@SuppressWarnings({"PMD.UnnecessaryFullyQualifiedName"})
public class NopDbMigrationChangePkBuilder{
    private Object[] values = new Object[3];

   
    public NopDbMigrationChangePkBuilder setVersion(java.lang.String value){
        this.values[0] = value;
        return this;
    }
   
    public NopDbMigrationChangePkBuilder setAttempt(java.lang.Integer value){
        this.values[1] = value;
        return this;
    }
   
    public NopDbMigrationChangePkBuilder setChangeId(java.lang.String value){
        this.values[2] = value;
        return this;
    }
   

    public OrmCompositePk build(){
        return OrmCompositePk.buildNotNull(NopDbMigrationChange.PK_PROP_NAMES,values);
    }
}
