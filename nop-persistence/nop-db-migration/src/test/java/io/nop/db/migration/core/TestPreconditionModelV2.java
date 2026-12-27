/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.db.migration.model.ColumnExistsPrecondition;
import io.nop.db.migration.model.CustomConditionPrecondition;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.DbmsPrecondition;
import io.nop.db.migration.model.EqlCheckPrecondition;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;
import io.nop.db.migration.model.IPreconditionContainer;
import io.nop.db.migration.model.IndexExistsPrecondition;
import io.nop.db.migration.model.NotPrecondition;
import io.nop.db.migration.model.OrPrecondition;
import io.nop.db.migration.model.RowCountPrecondition;
import io.nop.db.migration.model.SequenceExistsPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import io.nop.db.migration.model.TableIsEmptyPrecondition;
import io.nop.db.migration.model.ViewExistsPrecondition;
import io.nop.db.migration.precondition.PreconditionTypes;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 1: the v2 precondition model contract (nested containers, onFail,
 * block-level onFail synthesis, expect normalization, the single type table and
 * the model validator).
 */
class TestPreconditionModelV2 extends AbstractMigrationTestCase {

    private static final String ROOT = "/nop/db-migration/preconditions-v2";
    private static final String VALID = ROOT + "/valid";
    private static final String INVALID = ROOT + "/invalid";
    private static final String V2_CONTRACT = "/nop/db-migration/v2-contract";

    /**
     * V2 semantic checksum of the existing precondition-bearing fixture, captured
     * before the model change. A constant, not a recomputed value: a projection
     * change must fail loudly.
     */
    private static final String GOLDEN_V2_CHECKSUM =
        // WI23: the v2_all_elements fixture's programmable slot moved from
        // <customChange id=cc1> to <script id=sc1>, so the canonical projection
        // (and this golden vector) changed with it.
        "f43da8d2ad4e67bfc4f3a210e305bfaaf9c5480a9064dbfc0eaa1405e73b15d5";

    private final MigrationFileScanner scanner = new MigrationFileScanner();

    private DbMigrationModel load(String path) {
        return load(path, MigrationParseMode.STRICT);
    }

    private DbMigrationModel load(String path, MigrationParseMode mode) {
        IResource resource = VirtualFileSystem.instance().getResource(path);
        return scanner.loadMigration(resource, mode);
    }

    private static String file(String name) {
        return VALID + "/" + name;
    }

    private static String invalid(String name) {
        return INVALID + "/" + name;
    }

    // ---- model shape ----------------------------------------------------

    @Test
    void testNestedContainersAndLeavesFromXml() {
        AndPrecondition root = assertInstanceOf(AndPrecondition.class,
            load(file("V1.0.0__nested.migration.xml")).getPreconditions().get(0));
        assertEquals(MigrationModelValidator.ROOT_PRECONDITION_ID, root.getId());
        assertEquals(PreconditionOnFail.CONTINUE, root.getOnFail());
        assertEquals(2, root.getPreconditions().size());

        AndPrecondition userAnd = assertInstanceOf(AndPrecondition.class, root.getPreconditions().get(0));
        assertNull(userAnd.getOnFail(), "an undeclared node keeps null: the evaluator resolves HALT");
        OrPrecondition or = assertInstanceOf(OrPrecondition.class, userAnd.getPreconditions().get(0));
        assertEquals(PreconditionOnFail.WARN, or.getOnFail());

        NotPrecondition not = assertInstanceOf(NotPrecondition.class, or.getPreconditions().get(0));
        assertEquals(1, not.getPreconditions().size());
        TableExistsPrecondition table = assertInstanceOf(TableExistsPrecondition.class,
            not.getPreconditions().get(0));
        assertEquals("leaf-table", table.getId());
        assertEquals(PreconditionExpect.EXISTS, table.getExpect(),
            "expect=\"exists\" is normalized before the enum parser");

        ColumnExistsPrecondition column = assertInstanceOf(ColumnExistsPrecondition.class,
            or.getPreconditions().get(1));
        assertEquals(PreconditionExpect.NOT_EXISTS, column.getExpect(),
            "expect=\"notExists\" is normalized before the enum parser");

        DbmsPrecondition dbms = assertInstanceOf(DbmsPrecondition.class, userAnd.getPreconditions().get(1));
        assertEquals(Set.of("h2", "mysql"), dbms.getDbTypes());
        assertEquals(PreconditionExpect.EXISTS, dbms.getExpect());
    }

    @Test
    void testEveryLeafTypeParsesWithNullableOnFail() {
        DbMigrationModel model = load(file("V1.0.5__all_leaves.migration.xml"));
        assertEquals(15, model.getPreconditions().size());
        assertInstanceOf(TableExistsPrecondition.class, model.getPreconditions().get(0));
        assertInstanceOf(ColumnExistsPrecondition.class, model.getPreconditions().get(1));
        assertInstanceOf(IndexExistsPrecondition.class, model.getPreconditions().get(2));
        assertInstanceOf(ForeignKeyExistsPrecondition.class, model.getPreconditions().get(3));
        assertInstanceOf(ViewExistsPrecondition.class, model.getPreconditions().get(4));
        assertInstanceOf(SequenceExistsPrecondition.class, model.getPreconditions().get(5));
        assertInstanceOf(TableIsEmptyPrecondition.class, model.getPreconditions().get(6));
        assertInstanceOf(RowCountPrecondition.class, model.getPreconditions().get(7));
        assertInstanceOf(EqlCheckPrecondition.class, model.getPreconditions().get(8));
        assertInstanceOf(DbmsPrecondition.class, model.getPreconditions().get(9));
        assertInstanceOf(ChangeSetAppliedPrecondition.class, model.getPreconditions().get(10));
        assertInstanceOf(CustomConditionPrecondition.class, model.getPreconditions().get(11));
        assertInstanceOf(AndPrecondition.class, model.getPreconditions().get(12));
        assertInstanceOf(OrPrecondition.class, model.getPreconditions().get(13));
        assertInstanceOf(NotPrecondition.class, model.getPreconditions().get(14));

        for (DbPreconditionModel precondition : model.getPreconditions()) {
            assertNull(precondition.getOnFail(),
                "no xdef default: " + precondition.getId());
        }

        RowCountPrecondition rowCount = (RowCountPrecondition) model.getPreconditions().get(7);
        assertEquals(1L, rowCount.getMin());
        assertEquals(10L, rowCount.getMax());
    }

    // ---- block-level onFail --------------------------------------------

    @Test
    void testBlockOnFailSynthesizesRootAndWithoutWrapper() {
        DbMigrationModel model = load(file("V1.0.0__nested.migration.xml"));
        assertEquals(1, model.getPreconditions().size(),
            "the block-level onFail wraps every declared precondition in one root and");

        AndPrecondition root = (AndPrecondition) model.getPreconditions().get(0);
        assertEquals(MigrationModelValidator.ROOT_PRECONDITION_ID, root.getId());
        assertEquals(PreconditionOnFail.CONTINUE, root.getOnFail());
        assertEquals(2, root.getPreconditions().size());
        assertTrue(model.getPreconditions() instanceof List,
            "preconditions stays a List: no wrapper object");
    }

    @Test
    void testNoBlockOnFailDoesNotSynthesize() {
        DbMigrationModel model = load(file("V1.0.1__no_block_on_fail.migration.xml"));
        assertEquals(1, model.getPreconditions().size());
        assertInstanceOf(AndPrecondition.class, model.getPreconditions().get(0));
        assertEquals("plain-and", model.getPreconditions().get(0).getId());
    }

    @Test
    void testSingleChildWithBlockOnFailIsAllowed() {
        AndPrecondition root = assertInstanceOf(AndPrecondition.class,
            load(file("V1.0.2__single_child_block_on_fail.migration.xml")).getPreconditions().get(0));
        assertEquals(MigrationModelValidator.ROOT_PRECONDITION_ID, root.getId());
        assertEquals(PreconditionOnFail.WARN, root.getOnFail());
        assertEquals(1, root.getPreconditions().size(),
            "the synthesized root is exempt from the 2-child arity rule");
        assertEquals("only-child", root.getPreconditions().get(0).getId());
    }

    @Test
    void testOnFailDefaultPropagationAndExplicitOverride() {
        AndPrecondition root = (AndPrecondition) load(file("V1.0.0__nested.migration.xml"))
            .getPreconditions().get(0);
        AndPrecondition userAnd = (AndPrecondition) root.getPreconditions().get(0);
        OrPrecondition or = (OrPrecondition) userAnd.getPreconditions().get(0);
        NotPrecondition not = (NotPrecondition) or.getPreconditions().get(0);
        TableExistsPrecondition leaf = (TableExistsPrecondition) not.getPreconditions().get(0);

        PreconditionOnFail rootDefault = PreconditionOnFail.effective(root.getOnFail(), null);
        assertEquals(PreconditionOnFail.CONTINUE, rootDefault);

        PreconditionOnFail andDefault = PreconditionOnFail.effective(userAnd.getOnFail(), rootDefault);
        assertEquals(PreconditionOnFail.CONTINUE, andDefault,
            "the synthesized root default propagates through an undeclared container");

        PreconditionOnFail orDefault = PreconditionOnFail.effective(or.getOnFail(), andDefault);
        assertEquals(PreconditionOnFail.WARN, orDefault,
            "a nested container overrides its ancestor default for its subtree");

        PreconditionOnFail notDefault = PreconditionOnFail.effective(not.getOnFail(), orDefault);
        assertEquals(PreconditionOnFail.WARN, notDefault);
        assertEquals(PreconditionOnFail.WARN,
            PreconditionOnFail.effective(leaf.getOnFail(), notDefault),
            "an undeclared leaf inherits the nearest ancestor default");

        assertEquals(PreconditionOnFail.HALT,
            PreconditionOnFail.effective(PreconditionOnFail.HALT, PreconditionOnFail.WARN),
            "an explicit descendant value wins over the inherited default");
        assertEquals(PreconditionOnFail.HALT, PreconditionOnFail.effective(null, null),
            "null resolves to HALT at runtime");
    }

    @Test
    void testZeroChildrenWithBlockOnFailIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__zero_children_block_on_fail.migration.xml")));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationModelValidator.ROOT_PRECONDITION_ID, e.getParam(ARG_PRECONDITION_ID));
        assertTrue(String.valueOf(e.getParam("detail")).contains("at least one"));
    }

    @Test
    void testReservedRootIdConflictIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__reserved_id_conflict.migration.xml")));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationModelValidator.ROOT_PRECONDITION_ID, e.getParam(ARG_PRECONDITION_ID));
    }

    // ---- expect ---------------------------------------------------------

    @Test
    void testExpectSpellingsAndNull() {
        List<DbPreconditionModel> list = load(file("V1.0.3__expect_spellings.migration.xml")).getPreconditions();
        assertEquals(PreconditionExpect.EXISTS, ((TableExistsPrecondition) list.get(0)).getExpect());
        assertEquals(PreconditionExpect.NOT_EXISTS, ((TableExistsPrecondition) list.get(1)).getExpect());
        assertEquals(PreconditionExpect.EXISTS, ((TableExistsPrecondition) list.get(2)).getExpect());
        assertNull(((TableExistsPrecondition) list.get(3)).getExpect(),
            "an absent expect stays null; the evaluator interprets it as EXISTS");
    }

    @Test
    void testInvalidExpectIsRejectedByTheEnumDomain() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__unknown_expect.migration.xml")));
        assertEquals("nop.err.xlang.xdef.invalid-enum-value", e.getErrorCode());
    }

    // ---- unknown attributes ---------------------------------------------

    @Test
    void testUnknownAttributesLandInExtProps() {
        AndPrecondition and = (AndPrecondition) load(file("V1.0.4__unknown_attr.migration.xml"))
            .getPreconditions().get(0);
        assertEquals("on-container", and.getExtProp("extraAttr"));

        TableExistsPrecondition table = (TableExistsPrecondition) and.getPreconditions().get(0);
        assertEquals("kept", table.getExtProp("futureOption"),
            "unknown attributes follow platform XDSL semantics: ext props, not migration errors");
    }

    // ---- rejection matrix ------------------------------------------------

    @Test
    void testMissingIdIsRejectedByXdef() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__missing_id.migration.xml")));
        assertEquals("nop.err.xlang.xdsl.attr-value-is-empty", e.getErrorCode());
    }

    @Test
    void testDuplicateIdInSameContainerUsesPlatformErrorCode() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__duplicate_id_same_container.migration.xml")));
        assertEquals("nop.err.xlang.xdsl.multiple-node-has-same-unique-attr-value", e.getErrorCode());
    }

    @Test
    void testDuplicateIdAcrossContainersIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__duplicate_id_cross_container.migration.xml")));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("dup", e.getParam(ARG_PRECONDITION_ID));
    }

    @Test
    void testUnknownElementIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__unknown_element.migration.xml")));
        assertEquals("nop.err.xlang.xdsl.undefined-child-node", e.getErrorCode());
    }

    @Test
    void testLegacyModeDoesNotRelaxUnknownPreconditionType() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__unknown_element.migration.xml"), MigrationParseMode.LEGACY));
        assertEquals("nop.err.xlang.xdsl.undefined-child-node", e.getErrorCode(),
            "parse-mode=legacy has no strict=false exception for preconditions");
    }

    @Test
    void testUnknownOnFailIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__unknown_onfail.migration.xml")));
        assertEquals("nop.err.xlang.xdef.invalid-enum-value", e.getErrorCode());
    }

    @Test
    void testEmptyContainerIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__empty_and.migration.xml")));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("empty-and", e.getParam(ARG_PRECONDITION_ID));
    }

    @Test
    void testNotArityIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__not_two_children.migration.xml")));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("bad-not", e.getParam(ARG_PRECONDITION_ID));
    }

    @Test
    void testEqlCheckRejectsDml() {
        NopException e = assertThrows(NopException.class,
            () -> load(invalid("V1.0.0__eql_check_dml.migration.xml")));
        assertEquals(ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), e.getErrorCode());
    }

    // ---- existing fixture compatibility ---------------------------------

    @Test
    void testExistingV2ContractFixtureStillParses() {
        List<DbMigrationModel> migrations = scanner.scan(List.of(V2_CONTRACT));
        assertEquals(1, migrations.size());
        List<DbPreconditionModel> preconditions = migrations.get(0).getPreconditions();
        assertEquals(2, preconditions.size());
        assertEquals(PreconditionExpect.EXISTS, ((TableExistsPrecondition) preconditions.get(0)).getExpect());
        assertEquals(PreconditionExpect.NOT_EXISTS, ((ColumnExistsPrecondition) preconditions.get(1)).getExpect());
    }

    @Test
    void testChecksumGoldenSampleUnchanged() {
        DbMigrationModel model = load(V2_CONTRACT + "/V2.0.0__v2_all_elements.migration.xml");
        assertEquals(GOLDEN_V2_CHECKSUM,
            MigrationChecksumAlgorithms.checksum(MigrationChecksumAlgorithms.currentVersion(), model),
            "new attributes are null and therefore absent from the canonical projection");
    }

    // ---- single type table ----------------------------------------------

    @Test
    void testTypeTableDerivesTypeFromClass() {
        assertEquals("and", PreconditionTypes.typeOf(AndPrecondition.class));
        assertEquals("tableExists", PreconditionTypes.typeOf(TableExistsPrecondition.class));
        assertEquals("eqlCheck", PreconditionTypes.typeOf(EqlCheckPrecondition.class));
        assertEquals(15, PreconditionTypes.registeredTypes().size());
    }

    @Test
    void testTypeTableWalksSuperclassChain() {
        TableExistsPrecondition subclass = new TableExistsPrecondition() {
        };
        assertEquals("tableExists", PreconditionTypes.typeOf(subclass.getClass()));
    }

    @Test
    void testUnknownModelClassIsTypedFailure() {
        NopException e = assertThrows(NopException.class,
            () -> PreconditionTypes.typeOf(UnknownPrecondition.class));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
    }

    // ---- programmatic models -------------------------------------------

    @Test
    void testProgrammaticModelNeedsNoType() {
        AndPrecondition and = and("a", table("t1"), table("t2"));
        assertNull(and.getType());
        assertEquals("and", PreconditionTypes.typeOf(and));

        DbMigrationModel model = newModel(and);
        MigrationModelValidator.validate(model);
    }

    @Test
    void testProgrammaticUnknownTypeIsRejectedByTheValidator() {
        DbMigrationModel model = newModel(new UnknownPrecondition());
        NopException e = assertThrows(NopException.class, () -> MigrationModelValidator.validate(model));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
        assertEquals("1.0.0", e.getParam(ARG_VERSION));
        assertEquals("unknown", e.getParam(ARG_PRECONDITION_ID));
    }

    @Test
    void testDeclaredTypeMustMatchModelClass() {
        TableExistsPrecondition table = table("declared");
        table.setType("dbms");
        NopException e = assertThrows(NopException.class,
            () -> MigrationModelValidator.validate(newModel(table)));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testProgrammaticEmptyContainerAndNotArityAreRejected() {
        AndPrecondition empty = new AndPrecondition();
        empty.setId("empty");
        NopException emptyError = assertThrows(NopException.class,
            () -> MigrationModelValidator.validate(newModel(empty)));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), emptyError.getErrorCode());

        NotPrecondition not = new NotPrecondition();
        not.setId("bad-not");
        not.setPreconditions(new ArrayList<>(Arrays.asList(table("n1"), table("n2"))));
        NopException notError = assertThrows(NopException.class,
            () -> MigrationModelValidator.validate(newModel(not)));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), notError.getErrorCode());
    }

    @Test
    void testProgrammaticCrossContainerDuplicateIsRejected() {
        AndPrecondition and = and("a", table("shared"));
        DbMigrationModel model = newModel(and, table("shared"));
        NopException e = assertThrows(NopException.class, () -> MigrationModelValidator.validate(model));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testProgrammaticRootArityExemption() {
        AndPrecondition root = and(MigrationModelValidator.ROOT_PRECONDITION_ID, table("only"));
        MigrationModelValidator.validate(newModel(root));

        AndPrecondition notRoot = and("not-root", table("only"));
        assertThrows(NopException.class, () -> MigrationModelValidator.validate(newModel(notRoot)));
    }

    @Test
    void testContainerInterfaceIsImplementedByContainers() {
        AndPrecondition and = and("a", table("t1"), table("t2"));
        assertInstanceOf(IPreconditionContainer.class, and);
        assertSame(and.getPreconditions(), ((IPreconditionContainer) and).getPreconditions());
        assertFalse(and.getPreconditions().isEmpty());
    }

    // ---- helpers --------------------------------------------------------

    private static DbMigrationModel newModel(DbPreconditionModel... nodes) {
        DbMigrationModel model = new DbMigrationModel();
        model.setVersion("1.0.0");
        model.setPreconditions(new ArrayList<>(Arrays.asList(nodes)));
        return model;
    }

    private static AndPrecondition and(String id, DbPreconditionModel... children) {
        AndPrecondition and = new AndPrecondition();
        and.setId(id);
        and.setPreconditions(new ArrayList<>(Arrays.asList(children)));
        return and;
    }

    private static TableExistsPrecondition table(String id) {
        TableExistsPrecondition table = new TableExistsPrecondition();
        table.setId(id);
        table.setTableName("t");
        return table;
    }

    /**
     * A precondition model class that is deliberately not in the single type table.
     */
    static class UnknownPrecondition extends DbPreconditionModel {
        @Override
        public String getId() {
            return "unknown";
        }

        @Override
        public void setId(String id) {
        }

        @Override
        public String getType() {
            return null;
        }

        @Override
        public void setType(String type) {
        }

        @Override
        public PreconditionOnFail getOnFail() {
            return null;
        }

        @Override
        public void setOnFail(PreconditionOnFail onFail) {
        }
    }
}
