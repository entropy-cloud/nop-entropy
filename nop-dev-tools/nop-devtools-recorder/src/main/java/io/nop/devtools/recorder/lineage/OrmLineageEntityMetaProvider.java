package io.nop.devtools.recorder.lineage;

import io.nop.commons.type.StdDataType;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityJoinConditionModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.IEntityRelationModel;
import io.nop.orm.model.IOrmModel;
import io.nop.orm.OrmConstants;

/**
 * 平台 ORM 元模型 → 血缘实体元数据视图适配器（plan 2598 Phase 5）：
 * 供 {@link io.nop.devtools.recorder.export.RecordingBundleExporter} 与
 * {@link io.nop.devtools.recorder.replay.PreservePkFixtureLoader} 在真实 IoC 装配下
 * 消费平台 ORM 元模型（列 stdDataType / precision / PK / seq 生成标记 / to-one 外键）。
 *
 * <p>列键统一使用 propName（与采集器 Before/After-Image 的 orm_propName 键空间一致）。
 * 未知实体返回 null（求解器按启发式兜底）。
 */
public class OrmLineageEntityMetaProvider implements LineageEntityMetaProvider {
    private final IOrmSessionFactory sessionFactory;

    public OrmLineageEntityMetaProvider(IOrmSessionFactory sessionFactory) {
        this.sessionFactory = sessionFactory;
    }

    @Override
    public LineageEntityMeta meta(String entityName) {
        if (sessionFactory == null)
            return null;
        try {
            IOrmModel model = sessionFactory.getOrmModel();
            if (model == null)
                return null;
            IEntityModel entityModel = model.getEntityModel(entityName);
            if (entityModel == null)
                return null;
            return adapt(entityModel);
        } catch (Exception e) {
            return null;
        }
    }

    private LineageEntityMeta adapt(IEntityModel entityModel) {
        LineageEntityMeta meta = new LineageEntityMeta(entityModel.getName());
        for (IColumnModel col : entityModel.getColumns()) {
            StdDataType dataType = col.getStdDataType();
            String stdDataType = dataType == null ? null : dataType.name();
            meta.column(col.getName(), new LineageEntityMeta.ColumnMeta(col.getName(), stdDataType,
                    col.isPrimary(), col.containsTag(OrmConstants.TAG_SEQ)
                            || col.containsTag(OrmConstants.TAG_SEQ_DEFAULT),
                    col.getPrecision()));
        }
        for (IEntityRelationModel rel : entityModel.getRelations()) {
            if (!rel.isToOneRelation() || rel.getJoin() == null)
                continue;
            for (IEntityJoinConditionModel join : rel.getJoin()) {
                String leftProp = join.getLeftProp();
                String rightProp = join.getRightProp();
                if (leftProp != null && rightProp != null)
                    meta.relation(leftProp, rel.getRefEntityName(), rightProp);
            }
        }
        return meta;
    }
}
