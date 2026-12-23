package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.db.migration.model.ColumnExistsPrecondition;
import io.nop.db.migration.model.CustomConditionPrecondition;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.DbmsPrecondition;
import io.nop.db.migration.model.EqlCheckPrecondition;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;
import io.nop.db.migration.model.IndexExistsPrecondition;
import io.nop.db.migration.model.NotPrecondition;
import io.nop.db.migration.model.OrPrecondition;
import io.nop.db.migration.model.RowCountPrecondition;
import io.nop.db.migration.model.SequenceExistsPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import io.nop.db.migration.model.TableIsEmptyPrecondition;
import io.nop.db.migration.model.ViewExistsPrecondition;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;

/**
 * The single precondition type table: model class to type token.
 *
 * <p>The token is the XML element name, which is also the migration-file contract
 * (the union discriminator value). Lookup walks the superclass chain, so a subclass
 * or a Delta-generated subclass reuses the type declared for its base class. There is
 * exactly one table: dispatch must never fall back to a generated class name or to a
 * hand-written {@code type} field on programmatic models.</p>
 */
public final class PreconditionTypes {

    public static final String AND = "and";
    public static final String OR = "or";
    public static final String NOT = "not";

    private static final Map<Class<?>, String> TYPE_BY_CLASS;

    static {
        Map<Class<?>, String> map = new LinkedHashMap<>();
        map.put(AndPrecondition.class, AND);
        map.put(OrPrecondition.class, OR);
        map.put(NotPrecondition.class, NOT);
        map.put(TableExistsPrecondition.class, TableExistsChecker.PRECONDITION_TYPE);
        map.put(ColumnExistsPrecondition.class, ColumnExistsChecker.PRECONDITION_TYPE);
        map.put(IndexExistsPrecondition.class, IndexExistsChecker.PRECONDITION_TYPE);
        map.put(ForeignKeyExistsPrecondition.class, ForeignKeyExistsChecker.PRECONDITION_TYPE);
        map.put(CustomConditionPrecondition.class, CustomConditionChecker.PRECONDITION_TYPE);
        map.put(ViewExistsPrecondition.class, ViewExistsChecker.PRECONDITION_TYPE);
        map.put(SequenceExistsPrecondition.class, SequenceExistsChecker.PRECONDITION_TYPE);
        map.put(TableIsEmptyPrecondition.class, TableIsEmptyChecker.PRECONDITION_TYPE);
        map.put(RowCountPrecondition.class, RowCountChecker.PRECONDITION_TYPE);
        map.put(EqlCheckPrecondition.class, EqlCheckChecker.PRECONDITION_TYPE);
        map.put(DbmsPrecondition.class, DbmsChecker.PRECONDITION_TYPE);
        map.put(ChangeSetAppliedPrecondition.class, ChangeSetAppliedChecker.PRECONDITION_TYPE);
        TYPE_BY_CLASS = Collections.unmodifiableMap(map);
    }

    private PreconditionTypes() {
    }

    /**
     * Derives the type token of a precondition model class, walking the superclass chain.
     *
     * @throws NopException with {@code ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE} when no
     *                       class in the chain is registered; callers that know the
     *                       migration add version / precondition id to the error.
     */
    public static String typeOf(Class<?> modelClass) {
        if (modelClass == null) {
            throw unknownType(null);
        }
        for (Class<?> clazz = modelClass; clazz != null && clazz != Object.class; clazz = clazz.getSuperclass()) {
            String type = TYPE_BY_CLASS.get(clazz);
            if (type != null) {
                return type;
            }
        }
        throw unknownType(modelClass);
    }

    public static String typeOf(DbPreconditionModel model) {
        return typeOf(model == null ? null : model.getClass());
    }

    /**
     * Registered class-to-type pairs, for contract tests and diagnostics.
     */
    public static Map<Class<?>, String> registeredTypes() {
        return TYPE_BY_CLASS;
    }

    private static NopException unknownType(Class<?> modelClass) {
        return new NopException(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE)
            .param(ARG_PRECONDITION_TYPE, modelClass == null ? null : modelClass.getName());
    }
}
