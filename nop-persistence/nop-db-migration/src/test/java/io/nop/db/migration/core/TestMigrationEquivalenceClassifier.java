/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The dry-run equivalence-domain classifier (plan D12): every exclusion category
 * (a/b/c/d) has a fixture judged {@code OUT} with the right reason, the in-domain case is
 * judged {@code IN}, and the "looks mild but OUT" fixture (a guard on a table an earlier
 * change of the same run creates) is covered.
 */
class TestMigrationEquivalenceClassifier {

    @Test
    void testPlainMigrationIsInDomain() {
        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(), List.of(), Set.of(), Set.of(), false);

        assertEquals(MigrationEquivalenceDomain.IN, result.getDomain());
        assertNull(result.getReason());
    }

    @Test
    void testLedgerDependentPreconditionIsOut() {
        ChangeSetAppliedPrecondition precondition = new ChangeSetAppliedPrecondition();
        precondition.setId("p");
        precondition.setType("changeSetApplied");

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(precondition), List.of(), Set.of(), Set.of(), false);

        assertEquals(MigrationEquivalenceDomain.OUT, result.getDomain());
        assertEquals(MigrationEquivalenceReason.LEDGER_DEPENDENT_PRECONDITION, result.getReason());
    }

    @Test
    void testLedgerDependentPreconditionIsFoundInsideContainers() {
        io.nop.db.migration.model.AndPrecondition and = new io.nop.db.migration.model.AndPrecondition();
        and.setId("and");
        and.setType("and");
        ChangeSetAppliedPrecondition inner = new ChangeSetAppliedPrecondition();
        inner.setId("p");
        inner.setType("changeSetApplied");
        and.setPreconditions(new ArrayList<>(List.of(inner)));

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(and), List.of(), Set.of(), Set.of(), false);

        assertEquals(MigrationEquivalenceReason.LEDGER_DEPENDENT_PRECONDITION, result.getReason());
    }

    @Test
    void testGuardOnEarlierCreatedTableIsOut() {
        CreateTableChange change = createTable("t_guard");

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(),
                List.of(new MigrationEquivalenceClassifier.GuardedChange(change, "t_guard")),
                Set.of("t_guard"), Set.of(), false);

        assertEquals(MigrationEquivalenceDomain.OUT, result.getDomain());
        assertEquals(MigrationEquivalenceReason.GUARD_DEPENDS_ON_EARLIER_OBJECT, result.getReason());
    }

    @Test
    void testGuardOnEarlierAlteredTableIsOutAsAlteredObject() {
        CreateTableChange change = createTable("t_alt");

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(),
                List.of(new MigrationEquivalenceClassifier.GuardedChange(change, "t_alt")),
                Set.of(), Set.of("t_alt"), false);

        assertEquals(MigrationEquivalenceDomain.OUT, result.getDomain());
        assertEquals(MigrationEquivalenceReason.ALTERED_OBJECT, result.getReason());
    }

    @Test
    void testGuardOnUnrelatedTableIsInDomain() {
        CreateTableChange change = createTable("t_fresh");

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(),
                List.of(new MigrationEquivalenceClassifier.GuardedChange(change, "t_fresh")),
                Set.of("t_other"), Set.of(), false);

        assertEquals(MigrationEquivalenceDomain.IN, result.getDomain());
    }

    @Test
    void testWouldSeedWithPreconditionIsOutAsStateDependent() {
        TableExistsPrecondition precondition = new TableExistsPrecondition();
        precondition.setId("p");
        precondition.setType("tableExists");

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                true, List.of(precondition), List.of(), Set.of(), Set.of(), false);

        assertEquals(MigrationEquivalenceDomain.OUT, result.getDomain());
        assertEquals(MigrationEquivalenceReason.STATE_DEPENDENT, result.getReason());
    }

    @Test
    void testWouldSeedWithoutPreconditionIsInDomain() {
        // without preconditions the seeded row changes nothing the preview claims
        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                true, List.of(), List.of(), Set.of(), Set.of(), false);

        assertEquals(MigrationEquivalenceDomain.IN, result.getDomain());
    }

    @Test
    void testProjectionNeedIsOutWithTheProjectionReason() {
        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                false, List.of(), List.of(), Set.of(), Set.of(), true);

        assertEquals(MigrationEquivalenceDomain.OUT, result.getDomain());
        assertEquals(MigrationEquivalenceReason.LOGICAL_SCHEMA_PROJECTION, result.getReason());
    }

    @Test
    void testPrecedenceIsFixed() {
        // (b) outranks (a): a ledger-dependent precondition wins over the state dependency
        ChangeSetAppliedPrecondition precondition = new ChangeSetAppliedPrecondition();
        precondition.setId("p");
        precondition.setType("changeSetApplied");

        MigrationEquivalenceClassifier.Result result = MigrationEquivalenceClassifier.classify(
                true, List.of(precondition), List.of(), Set.of("t"), Set.of(), true);

        assertEquals(MigrationEquivalenceReason.LEDGER_DEPENDENT_PRECONDITION, result.getReason());
    }

    @Test
    void testProjectionNeedIsRecognizedOnEqlChanges() {
        io.nop.db.migration.model.EqlChange eql = new io.nop.db.migration.model.EqlChange();
        eql.setId("c-eql");
        eql.setType("eql");

        assertTrue(MigrationEquivalenceClassifier.needsProjection(eql));
        CreateTableChange create = createTable("t");
        assertTrue(!MigrationEquivalenceClassifier.needsProjection(create));
    }

    @Test
    void testPreconditionTypesCollectEveryNode() {
        io.nop.db.migration.model.AndPrecondition and = new io.nop.db.migration.model.AndPrecondition();
        and.setId("and");
        and.setType("and");
        TableExistsPrecondition inner = new TableExistsPrecondition();
        inner.setId("p");
        inner.setType("tableExists");
        and.setPreconditions(new ArrayList<>(List.of(inner)));
        ChangeSetAppliedPrecondition second = new ChangeSetAppliedPrecondition();
        second.setId("p2");
        second.setType("changeSetApplied");

        Set<String> types = MigrationEquivalenceClassifier.preconditionTypes(List.of(and, second));

        assertEquals(Set.of("and", "tableExists", "changeSetApplied"), types);
    }

    private static CreateTableChange createTable(String name) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + name);
        change.setType("createTable");
        change.setName(name);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }
}
