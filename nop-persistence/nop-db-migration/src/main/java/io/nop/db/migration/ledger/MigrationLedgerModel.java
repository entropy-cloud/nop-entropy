package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmModel;
import io.nop.orm.model.loader.OrmModelLoader;

import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_MODEL_INVALID;

/**
 * Metadata entry of the migration ledger (design 01 §6.1, D11). The whole
 * ledger schema is owned by one ORM resource; this class loads it through the
 * regular Delta-aware {@link OrmModelLoader} and exposes the two ledger
 * entities. It never creates an ORM session: runtime row access uses
 * {@code IJdbcTemplate} with the column codes of these models, and the
 * generated entity classes are only transient typed row carriers.
 */
public class MigrationLedgerModel {
    public static final String ORM_RESOURCE_PATH = "/nop/db-migration/orm/app.orm.xml";

    public static final String HISTORY_ENTITY_NAME = "io.nop.db.migration.entity.NopDbMigrationHistory";
    public static final String CHANGE_ENTITY_NAME = "io.nop.db.migration.entity.NopDbMigrationChange";
    public static final String MARKER_ENTITY_NAME = "io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade";

    public static final String HISTORY_TABLE_NAME = "nop_db_migration_history";
    public static final String CHANGE_TABLE_NAME = "nop_db_migration_change";
    public static final String MARKER_TABLE_NAME = "nop_db_migration_ledger_upgrade";

    /**
     * Column property names the runtime row access relies on. A model edit that
     * removes or renames one of them fails loudly here instead of producing a
     * silent hand-written fallback.
     */
    private static final String[] HISTORY_REQUIRED_PROPS = {
            "version", "state", "attempt", "attemptKind", "applyAttempt", "type", "description",
            "checksum", "checksumVersion", "installedOn", "installedBy", "executionTime",
            "errorCode", "errorMessage"
    };

    private static final String[] CHANGE_REQUIRED_PROPS = {
            "version", "attempt", "changeId", "runKind", "applyAttempt", "changeOrder", "changeType",
            "state", "checksum", "checksumVersion", "executionTime", "errorCode", "errorMessage",
            "compensatedByAttempt", "installedOn"
    };

    private static final String[] MARKER_REQUIRED_PROPS = {
            "id", "stage", "sourceTableName", "sourceShape", "startedOn", "updatedOn",
            "sourceRowCount", "mappedRowCount", "detail"
    };

    /**
     * The before-image columns of the change entity (plan D5). They are deliberately not
     * part of {@link #CHANGE_REQUIRED_PROPS}: the standard row access never projects them.
     * Only the dedicated before-image read/write entries of the ledger store use them.
     */
    public static final String PROP_BEFORE_IMAGE_STATUS = "beforeImageStatus";
    public static final String PROP_BEFORE_IMAGE_KIND = "beforeImageKind";
    public static final String PROP_BEFORE_IMAGE_REASON = "beforeImageReason";
    public static final String PROP_BEFORE_IMAGE = "beforeImage";

    /** The small header columns: always readable without touching the content CLOB. */
    public static final String[] CHANGE_BEFORE_IMAGE_HEADER_PROPS = {
            PROP_BEFORE_IMAGE_STATUS, PROP_BEFORE_IMAGE_KIND, PROP_BEFORE_IMAGE_REASON
    };

    /** Every before-image column, including the content CLOB. */
    public static final String[] CHANGE_BEFORE_IMAGE_PROPS = {
            PROP_BEFORE_IMAGE_STATUS, PROP_BEFORE_IMAGE_KIND, PROP_BEFORE_IMAGE_REASON,
            PROP_BEFORE_IMAGE
    };

    private final OrmModel ormModel;
    private final OrmEntityModel historyEntity;
    private final OrmEntityModel changeEntity;
    private final OrmEntityModel markerEntity;

    private MigrationLedgerModel(OrmModel ormModel) {
        this.ormModel = ormModel;
        this.historyEntity = requireEntity(ormModel, HISTORY_ENTITY_NAME, HISTORY_TABLE_NAME);
        this.changeEntity = requireEntity(ormModel, CHANGE_ENTITY_NAME, CHANGE_TABLE_NAME);
        this.markerEntity = requireEntity(ormModel, MARKER_ENTITY_NAME, MARKER_TABLE_NAME);

        for (String prop : HISTORY_REQUIRED_PROPS) {
            requireColumn(historyEntity, prop);
        }
        for (String prop : CHANGE_REQUIRED_PROPS) {
            requireColumn(changeEntity, prop);
        }
        for (String prop : MARKER_REQUIRED_PROPS) {
            requireColumn(markerEntity, prop);
        }
        for (String prop : CHANGE_BEFORE_IMAGE_PROPS) {
            requireColumn(changeEntity, prop);
        }
    }

    public static MigrationLedgerModel load() {
        return load(ORM_RESOURCE_PATH);
    }

    public static MigrationLedgerModel load(String ormResourcePath) {
        return load(VirtualFileSystem.instance().getResource(ormResourcePath));
    }

    public static MigrationLedgerModel load(IResource resource) {
        return fromOrmModel(new OrmModelLoader().loadFromResource(resource, false));
    }

    public static MigrationLedgerModel fromOrmModel(OrmModel ormModel) {
        return new MigrationLedgerModel(ormModel);
    }

    private static OrmEntityModel requireEntity(OrmModel ormModel, String entityName, String tableName) {
        IEntityModel entity = ormModel.getEntityModel(entityName);
        if (entity == null) {
            throw new NopException(ERR_DB_MIGRATION_LEDGER_MODEL_INVALID)
                    .param(ARG_DETAIL, "entity " + entityName + " is not declared in the ledger ORM model");
        }
        if (!tableName.equals(entity.getTableName())) {
            throw new NopException(ERR_DB_MIGRATION_LEDGER_MODEL_INVALID)
                    .param(ARG_DETAIL, "entity " + entityName + " must use table " + tableName
                            + " but declares " + entity.getTableName());
        }
        return (OrmEntityModel) entity;
    }

    public static IColumnModel requireColumn(IEntityModel entity, String propName) {
        IColumnModel column = entity.getColumn(propName, true);
        if (column == null) {
            throw new NopException(ERR_DB_MIGRATION_LEDGER_MODEL_INVALID)
                    .param(ARG_DETAIL, "entity " + entity.getName() + " has no column " + propName);
        }
        return column;
    }

    public OrmModel getOrmModel() {
        return ormModel;
    }

    public OrmEntityModel getHistoryEntity() {
        return historyEntity;
    }

    public OrmEntityModel getChangeEntity() {
        return changeEntity;
    }

    /**
     * The auxiliary upgrade marker entity (D6). It is not one of the two ledger
     * data tables: {@link #getLedgerEntities()} deliberately excludes it.
     */
    public OrmEntityModel getMarkerEntity() {
        return markerEntity;
    }

    /**
     * The entities whose tables make up the ledger (history first, change second).
     */
    public List<IEntityModel> getLedgerEntities() {
        return Arrays.asList(historyEntity, changeEntity);
    }

    public IEntityModel getEntityByTableName(String tableName) {
        if (HISTORY_TABLE_NAME.equals(tableName)) {
            return historyEntity;
        }
        if (CHANGE_TABLE_NAME.equals(tableName)) {
            return changeEntity;
        }
        throw new NopException(ERR_DB_MIGRATION_LEDGER_MODEL_INVALID)
                .param(ARG_DETAIL, "no ledger entity for table " + tableName);
    }

    public static String columnCode(IEntityModel entity, String propName) {
        return requireColumn(entity, propName).getCode();
    }

    public String historyColumn(String propName) {
        return columnCode(historyEntity, propName);
    }

    public String changeColumn(String propName) {
        return columnCode(changeEntity, propName);
    }

    /**
     * Creates a transient history row carrier attached to the ORM entity model.
     * It is not managed by an ORM session; values are read/written through the
     * generated typed properties.
     */
    public NopDbMigrationHistory newHistoryEntity() {
        NopDbMigrationHistory entity = new NopDbMigrationHistory();
        entity.orm_entityModel(historyEntity);
        return entity;
    }

    /**
     * Creates a transient change row carrier attached to the ORM entity model.
     */
    public NopDbMigrationChange newChangeEntity() {
        NopDbMigrationChange entity = new NopDbMigrationChange();
        entity.orm_entityModel(changeEntity);
        return entity;
    }

    /**
     * Creates a transient upgrade marker row carrier attached to the ORM entity model.
     */
    public NopDbMigrationLedgerUpgrade newMarkerEntity() {
        NopDbMigrationLedgerUpgrade entity = new NopDbMigrationLedgerUpgrade();
        entity.orm_entityModel(markerEntity);
        return entity;
    }
}
