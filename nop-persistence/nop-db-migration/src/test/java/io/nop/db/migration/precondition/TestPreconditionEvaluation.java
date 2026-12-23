/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationFileScanner;
import io.nop.db.migration.core.MigrationModelValidator;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.IPreconditionContainer;
import io.nop.db.migration.model.NotPrecondition;
import io.nop.db.migration.model.OrPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 2: the recursive precondition evaluator - truth tables, onFail
 * inheritance, severity order, type-token dispatch and error propagation.
 */
class TestPreconditionEvaluation extends AbstractMigrationTestCase {

    private static final String ROOT = MigrationModelValidator.ROOT_PRECONDITION_ID;

    private MigrationContext context;

    @BeforeEach
    void setUpContext() {
        context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
    }

    // ------------------------------------------------------------------
    // tree builders
    // ------------------------------------------------------------------

    private static TableExistsPrecondition table(String id, PreconditionOnFail onFail) {
        TableExistsPrecondition node = new TableExistsPrecondition();
        node.setId(id);
        node.setOnFail(onFail);
        return node;
    }

    private static AndPrecondition and(String id, PreconditionOnFail onFail, DbPreconditionModel... children) {
        AndPrecondition node = new AndPrecondition();
        node.setId(id);
        node.setOnFail(onFail);
        node.setPreconditions(Arrays.asList(children));
        return node;
    }

    private static OrPrecondition or(String id, PreconditionOnFail onFail, DbPreconditionModel... children) {
        OrPrecondition node = new OrPrecondition();
        node.setId(id);
        node.setOnFail(onFail);
        node.setPreconditions(Arrays.asList(children));
        return node;
    }

    private static NotPrecondition not(String id, PreconditionOnFail onFail, DbPreconditionModel child) {
        NotPrecondition node = new NotPrecondition();
        node.setId(id);
        node.setOnFail(onFail);
        node.setPreconditions(List.of(child));
        return node;
    }

    private PreconditionEvaluationResult evaluate(ProbeChecker probe, DbPreconditionModel... roots) {
        return new PreconditionEvaluator(Map.of(probe.getPreconditionType(), probe))
                .evaluate(Arrays.asList(roots), PreconditionEvaluationContext.of(context));
    }

    // ------------------------------------------------------------------
    // truth table
    // ------------------------------------------------------------------

    @Test
    void testThreeLevelAndOrNotTruthTable() {
        for (boolean a : new boolean[]{true, false}) {
            for (boolean b : new boolean[]{true, false}) {
                for (boolean c : new boolean[]{true, false}) {
                    ProbeChecker probe = new ProbeChecker("tableExists",
                        Map.of("a", a, "b", b, "c", c));
                    AndPrecondition root = and("root", null,
                        or("level-2-or", null,
                            table("a", null),
                            not("level-3-not", null, table("b", null))),
                        table("c", null));

                    boolean expected = (a || !b) && c;
                    assertEquals(expected, evaluate(probe, root).isSatisfied(),
                        "and(or(a, not(b)), c) with a=" + a + ", b=" + b + ", c=" + c);
                    assertEquals(List.of("a", "b", "c"), probe.visited,
                        "no short-circuit: every leaf is evaluated exactly once");
                }
            }
        }
    }

    @Test
    void testOrNeedsOnlyOneSatisfiedChild() {
        ProbeChecker probe = new ProbeChecker("tableExists", Map.of("a", true, "b", false));
        assertTrue(evaluate(probe, or("or", null, table("a", null), table("b", null))).isSatisfied());
    }

    @Test
    void testNotNegatesItsOnlyChild() {
        assertFalse(evaluate(new ProbeChecker("tableExists", Map.of("a", true)),
            not("not", null, table("a", null))).isSatisfied());
        assertTrue(evaluate(new ProbeChecker("tableExists", Map.of("a", false)),
            not("not", null, table("a", null))).isSatisfied());
    }

    @Test
    void testExpectMatrixWithRealCheckers() {
        jdbcTemplate.executeUpdate(io.nop.core.lang.sql.SQL.begin()
            .append("CREATE TABLE expect_matrix_t (id INT)").end());

        Map<String, IPreconditionChecker> checkers = new LinkedHashMap<>();
        checkers.put("tableExists", new TableExistsChecker());
        PreconditionEvaluator evaluator = new PreconditionEvaluator(checkers);

        // and/or need two children: one satisfied probe and one unsatisfied probe
        for (PreconditionExpect expect : new PreconditionExpect[]{PreconditionExpect.EXISTS,
            PreconditionExpect.NOT_EXISTS}) {
            TableExistsPrecondition existing = expectLeaf("existing", "expect_matrix_t", expect);
            TableExistsPrecondition missing = expectLeaf("missing", "expect_matrix_absent_t", expect);
            boolean existingProbe = expect == PreconditionExpect.EXISTS;

            assertEquals(existingProbe, evaluator.evaluate(List.of(existing),
                PreconditionEvaluationContext.of(context)).isSatisfied(),
                "leaf with expect=" + expect);
            assertEquals(!existingProbe, evaluator.evaluate(List.of(not("not", null, existing)),
                PreconditionEvaluationContext.of(context)).isSatisfied(),
                "not with expect=" + expect);
            assertFalse(evaluator.evaluate(List.of(and("and", null, existing, missing)),
                PreconditionEvaluationContext.of(context)).isSatisfied(),
                "and(existing, missing) with expect=" + expect);
            assertTrue(evaluator.evaluate(List.of(or("or", null, existing, missing)),
                PreconditionEvaluationContext.of(context)).isSatisfied(),
                "or(existing, missing) with expect=" + expect);
        }
    }

    private static TableExistsPrecondition expectLeaf(String id, String tableName,
                                                      PreconditionExpect expect) {
        TableExistsPrecondition node = new TableExistsPrecondition();
        node.setId(id);
        node.setTableName(tableName);
        node.setExpect(expect);
        return node;
    }

    // ------------------------------------------------------------------
    // arity
    // ------------------------------------------------------------------

    @Test
    void testEmptyAndOrIsATypedError() {
        ProbeChecker probe = new ProbeChecker("tableExists", Map.of());
        for (DbPreconditionModel node : new DbPreconditionModel[]{
            and("empty-and", null), or("empty-or", null)}) {
            NopException e = assertThrows(NopException.class, () -> evaluate(probe, node));
            assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        }
    }

    @Test
    void testSingleChildAndIsRejectedExceptForTheSynthesizedRoot() {
        ProbeChecker probe = new ProbeChecker("tableExists", Map.of("a", true));
        NopException e = assertThrows(NopException.class,
            () -> evaluate(probe, and("user-and", null, table("a", null))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());

        assertTrue(evaluate(probe, and(ROOT, PreconditionOnFail.CONTINUE, table("a", null))).isSatisfied(),
            "the block-level root carries a default only and is exempt from the two-child rule");
    }

    @Test
    void testNotArityIsExactlyOne() {
        ProbeChecker probe = new ProbeChecker("tableExists", Map.of("a", true));
        NopException empty = assertThrows(NopException.class,
            () -> evaluate(probe, notWithChildren("not-empty", List.of())));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), empty.getErrorCode());

        NopException two = assertThrows(NopException.class,
            () -> evaluate(probe, notWithChildren("not-two", List.of(table("a", null), table("b", null)))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), two.getErrorCode());
    }

    private static NotPrecondition notWithChildren(String id, List<DbPreconditionModel> children) {
        NotPrecondition node = new NotPrecondition();
        node.setId(id);
        node.setPreconditions(children);
        return node;
    }

    // ------------------------------------------------------------------
    // onFail inheritance
    // ------------------------------------------------------------------

    @Test
    void testOnFailInheritanceMatrix() {
        // block-level root default is inherited by a child that declares nothing
        assertEquals(PreconditionOnFail.CONTINUE,
            evaluate(failing("a"), and(ROOT, PreconditionOnFail.CONTINUE, table("a", null))).getAction());

        // an explicit child value wins over the container default
        assertEquals(PreconditionOnFail.HALT,
            evaluate(failing("a"), and(ROOT, PreconditionOnFail.CONTINUE,
                table("a", PreconditionOnFail.HALT))).getAction());

        // a nested container default overrides the outer default for its descendants
        assertEquals(PreconditionOnFail.WARN,
            evaluate(failing("a", "b"), and(ROOT, PreconditionOnFail.CONTINUE,
                or("inner", PreconditionOnFail.WARN, table("a", null), table("b", null)))).getAction());

        // nothing declared anywhere resolves to HALT at runtime
        assertEquals(PreconditionOnFail.HALT, evaluate(failing("a"), table("a", null)).getAction());
        assertEquals(PreconditionOnFail.HALT, PreconditionOnFail.effective(null, null));
        assertEquals(PreconditionOnFail.WARN, PreconditionOnFail.effective(
            PreconditionOnFail.WARN, PreconditionOnFail.HALT), "own value wins over the default");
    }

    private static ProbeChecker failing(String... ids) {
        Map<String, Boolean> results = new LinkedHashMap<>();
        for (String id : ids) {
            results.put(id, false);
        }
        return new ProbeChecker("tableExists", results);
    }

    // ------------------------------------------------------------------
    // severity order
    // ------------------------------------------------------------------

    @Test
    void testSeverityOrderIsTotalAndIndependentOfDeclarationOrder() {
        List<PreconditionOnFail> all = List.of(PreconditionOnFail.CONTINUE,
            PreconditionOnFail.WARN, PreconditionOnFail.MARK_RAN, PreconditionOnFail.HALT);
        assertEquals(PreconditionOnFail.HALT, actionFor(all));
        assertEquals(PreconditionOnFail.HALT, actionFor(reversed(all)),
            "declaration order never decides the action");

        assertEquals(PreconditionOnFail.MARK_RAN, actionFor(List.of(
            PreconditionOnFail.CONTINUE, PreconditionOnFail.MARK_RAN, PreconditionOnFail.WARN)));
        assertEquals(PreconditionOnFail.WARN, actionFor(List.of(
            PreconditionOnFail.CONTINUE, PreconditionOnFail.WARN)));
        assertEquals(PreconditionOnFail.CONTINUE, actionFor(List.of(PreconditionOnFail.CONTINUE)));
    }

    private PreconditionOnFail actionFor(List<PreconditionOnFail> actions) {
        Map<String, Boolean> results = new LinkedHashMap<>();
        List<DbPreconditionModel> children = new ArrayList<>();
        for (int i = 0; i < actions.size(); i++) {
            String id = "p" + i;
            results.put(id, false);
            children.add(table(id, actions.get(i)));
        }
        AndPrecondition root = and(ROOT, null, children.toArray(new DbPreconditionModel[0]));
        return evaluate(new ProbeChecker("tableExists", results), root).getAction();
    }

    private static <T> List<T> reversed(List<T> values) {
        List<T> copy = new ArrayList<>(values);
        java.util.Collections.reverse(copy);
        return copy;
    }

    // ------------------------------------------------------------------
    // dispatch by type token
    // ------------------------------------------------------------------

    @Test
    void testDispatchUsesTheDerivedTypeTokenNotTheConcreteClass() {
        ProbeChecker probe = new ProbeChecker("tableExists", Map.of("derived", true));
        // a subclass reuses the type of its base class; no hand-written type is set
        DerivedTableExists node = new DerivedTableExists();
        node.setId("derived");

        assertTrue(evaluate(probe, node).isSatisfied());
        assertEquals(List.of("derived"), probe.visited);
        assertEquals("tableExists", PreconditionTypes.typeOf(DerivedTableExists.class),
            "the superclass chain is walked");
    }

    @Test
    void testUnknownModelClassFailsTyped() {
        UnknownPrecondition node = new UnknownPrecondition();
        node.setId("unknown");

        NopException e = assertThrows(NopException.class, () -> PreconditionTypes.typeOf(node));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testUnregisteredCheckerIsRejectedBeforeEvaluation() {
        NopException e = assertThrows(NopException.class,
            () -> new PreconditionEvaluator(Map.of()).requireRegisteredCheckers(
                List.of(table("a", null)), "1.0.0"));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
        assertEquals("a", e.getParam(ARG_PRECONDITION_ID));
    }

    @Test
    void testUnknownCheckerIsNotSwallowedByContinue() {
        AndPrecondition root = and(ROOT, PreconditionOnFail.CONTINUE, table("a", null));
        NopException e = assertThrows(NopException.class,
            () -> new PreconditionEvaluator(Map.of())
                .evaluate(List.of(root), PreconditionEvaluationContext.of(context)));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode(),
            "onFail=CONTINUE never turns an unknown type into a pass");
    }

    // ------------------------------------------------------------------
    // errors are never swallowed by onFail
    // ------------------------------------------------------------------

    @Test
    void testCheckerExceptionIsNeverSwallowedByContinueOrWarn() {
        IPreconditionChecker throwing = new IPreconditionChecker() {
            @Override
            public String getPreconditionType() {
                return "tableExists";
            }

            @Override
            public PreconditionCheckResult check(AbstractComponentModel precondition,
                                                 PreconditionEvaluationContext evaluationContext) {
                throw new NopException(ERR_DB_MIGRATION_PRECONDITION_FAILED);
            }
        };

        for (PreconditionOnFail onFail : new PreconditionOnFail[]{
            PreconditionOnFail.CONTINUE, PreconditionOnFail.WARN}) {
            NopException e = assertThrows(NopException.class,
                () -> new PreconditionEvaluator(Map.of("tableExists", throwing))
                    .evaluate(List.of(and(ROOT, onFail, table("a", null))),
                        PreconditionEvaluationContext.of(context)));
            assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode(),
                "onFail=" + onFail + " must not swallow a checker exception");
        }
    }

    @Test
    void testCheckerReturningNullIsATypedError() {
        IPreconditionChecker hollow = new IPreconditionChecker() {
            @Override
            public String getPreconditionType() {
                return "tableExists";
            }

            @Override
            public PreconditionCheckResult check(AbstractComponentModel precondition,
                                                 PreconditionEvaluationContext evaluationContext) {
                return null;
            }
        };

        NopException e = assertThrows(NopException.class,
            () -> new PreconditionEvaluator(Map.of("tableExists", hollow))
                .evaluate(List.of(table("a", null)), PreconditionEvaluationContext.of(context)));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
    }

    // ------------------------------------------------------------------
    // XML -> model -> evaluator (block-level onFail participates in inheritance)
    // ------------------------------------------------------------------

    @Test
    void testParsedBlockOnFailIsInheritedAndOverridden() {
        DbMigrationModel model = scanByVersion("1.0.2");
        assertEquals(PreconditionOnFail.WARN, model.getPreconditions().get(0).getOnFail());

        PreconditionEvaluationContext evaluationContext =
            new PreconditionEvaluationContext(context, model, null, "PENDING", 0);
        ProbeChecker probe = new ProbeChecker("tableExists", Map.of("only-child", false));

        assertEquals(PreconditionOnFail.WARN,
            new PreconditionEvaluator(Map.of("tableExists", probe))
                .evaluate(model.getPreconditions(), evaluationContext).getAction(),
            "the synthesized root's onFail is the inherited default");

        ((IPreconditionContainer) model.getPreconditions().get(0)).getPreconditions().get(0)
            .setOnFail(PreconditionOnFail.HALT);
        assertEquals(PreconditionOnFail.HALT,
            new PreconditionEvaluator(Map.of("tableExists", probe))
                .evaluate(model.getPreconditions(), evaluationContext).getAction(),
            "an explicit child value overrides the inherited default");
    }

    @Test
    void testParsedNestedContainerDefaultOverridesTheBlockDefault() {
        DbMigrationModel model = scanByVersion("1.0.0");
        PreconditionEvaluationContext evaluationContext =
            new PreconditionEvaluationContext(context, model, null, "PENDING", 0);

        Map<String, IPreconditionChecker> probes = new LinkedHashMap<>();
        for (String type : List.of("tableExists", "columnExists", "dbms", "sequenceExists")) {
            probes.put(type, new ProbeChecker(type, Map.of(
                "leaf-table", true, "leaf-column", false, "leaf-dbms", false, "leaf-sequence", false)));
        }

        assertEquals(PreconditionOnFail.WARN,
            new PreconditionEvaluator(probes).evaluate(model.getPreconditions(), evaluationContext).getAction(),
            "level-2-or declares WARN below the block-level CONTINUE root");
    }

    private DbMigrationModel scanByVersion(String version) {
        List<DbMigrationModel> migrations = new MigrationFileScanner()
            .scan("/nop/db-migration/preconditions-v2/valid", MigrationParseMode.STRICT);
        for (DbMigrationModel migration : migrations) {
            if (version.equals(migration.getVersion())) {
                return migration;
            }
        }
        throw new IllegalStateException("no fixture with version " + version);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    static class DerivedTableExists extends TableExistsPrecondition {
    }

    static class UnknownPrecondition extends DbPreconditionModel {
        private String id;
        private String type;
        private PreconditionOnFail onFail;

        @Override
        public String getId() {
            return id;
        }

        @Override
        public void setId(String id) {
            this.id = id;
        }

        @Override
        public String getType() {
            return type;
        }

        @Override
        public void setType(String type) {
            this.type = type;
        }

        @Override
        public PreconditionOnFail getOnFail() {
            return onFail;
        }

        @Override
        public void setOnFail(PreconditionOnFail onFail) {
            this.onFail = onFail;
        }
    }

    /**
     * Records every dispatched leaf and returns a configured result.
     */
    static final class ProbeChecker implements IPreconditionChecker {
        private final String type;
        private final Map<String, Boolean> results;
        final List<String> visited = new ArrayList<>();

        ProbeChecker(String type, Map<String, Boolean> results) {
            this.type = type;
            this.results = results;
        }

        @Override
        public String getPreconditionType() {
            return type;
        }

        @Override
        public PreconditionCheckResult check(AbstractComponentModel precondition,
                                             PreconditionEvaluationContext evaluationContext) {
            String id = ((DbPreconditionModel) precondition).getId();
            visited.add(id);
            Boolean value = results.get(id);
            if (value == null) {
                throw new IllegalStateException("unexpected precondition leaf: " + id);
            }
            return value ? PreconditionCheckResult.satisfied()
                : PreconditionCheckResult.unsatisfied("probe [" + id + "] is false");
        }
    }
}
