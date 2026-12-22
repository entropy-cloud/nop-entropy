package io.nop.db.migration.entity;

import io.nop.api.core.annotations.biz.BizObjName;
import io.nop.db.migration.entity._gen._NopDbMigrationChange;

import io.nop.db.migration.entity._gen.NopDbMigrationChangePkBuilder;


@BizObjName("NopDbMigrationChange")
public class NopDbMigrationChange extends _NopDbMigrationChange{


    public static NopDbMigrationChangePkBuilder newPk(){
        return new NopDbMigrationChangePkBuilder();
    }

}
