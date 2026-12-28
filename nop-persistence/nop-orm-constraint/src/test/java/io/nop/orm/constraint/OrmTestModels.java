/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import io.nop.commons.type.StdSqlType;
import io.nop.orm.model.OrmAliasModel;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmComputePropModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure model-level fixtures (TestOrmComputePropModel precedent): an initialized
 * {@link OrmEntityModel} carrying a mandatory column, a plain column, a {@code mapToProp}-style
 * alias and a computed property. No database is involved.
 */
final class OrmTestModels {

    static final String ENTITY_NAME = "test.Wi5OrmTarget";

    private OrmTestModels() {
    }

    static OrmEntityModel entityModel() {
        OrmColumnModel name = new OrmColumnModel();
        name.setName("name");
        name.setCode("NAME");
        name.setPropId(1);
        name.setStdSqlType(StdSqlType.VARCHAR);
        name.setMandatory(true);

        OrmColumnModel amount = new OrmColumnModel();
        amount.setName("amount");
        amount.setCode("AMOUNT");
        amount.setPropId(2);
        amount.setStdSqlType(StdSqlType.DOUBLE);

        OrmAliasModel alias = new OrmAliasModel();
        alias.setName("userName");
        alias.setPropPath("name");

        // a single-column primary key keeps the model initializer happy (no database involved)
        OrmColumnModel sid = new OrmColumnModel();
        sid.setName("sid");
        sid.setCode("SID");
        sid.setPropId(3);
        sid.setStdSqlType(StdSqlType.VARCHAR);
        sid.setPrimary(true);

        OrmComputePropModel compute = new OrmComputePropModel();
        compute.setName("displayName");
        compute.setGetter(ctx -> {
            io.nop.orm.constraint.OrmTestModels.FakeEntity entityBean =
                    (io.nop.orm.constraint.OrmTestModels.FakeEntity) ((io.nop.core.lang.eval.IEvalScope) ctx)
                            .getLocalValue(io.nop.orm.model.OrmModelConstants.VAR_ENTITY);
            return "orm-computed:" + entityBean.getName();
        });
        List<io.nop.orm.model.OrmComputePropModel> computes = new ArrayList<>();
        computes.add(compute);

        OrmEntityModel entity = new OrmEntityModel();
        entity.setName(ENTITY_NAME);
        entity.setTableName("WI5_ORM_TARGET");
        entity.setColumns(new ArrayList<>(List.of(sid, name, amount)));
        entity.setAliases(new ArrayList<>(List.of(alias)));
        entity.setComputes(computes);

        OrmModel model = new OrmModel();
        model.setEntities(List.of(entity));
        model.init();
        return entity;
    }

    /** Simple value holder standing in for an entity instance (no generated classes). */
    static class FakeEntity {
        final java.util.Map<String, Object> props = new java.util.HashMap<>();

        public Object getName() {
            return props.get("name");
        }

        public Object getAmount() {
            return props.get("amount");
        }
    }
}
