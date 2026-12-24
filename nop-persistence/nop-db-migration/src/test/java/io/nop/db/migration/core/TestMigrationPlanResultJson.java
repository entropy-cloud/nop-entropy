/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.lang.json.JsonTool;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The golden JSON documents of D6 (plan Phase 4): the key order, the always-present key
 * rule, the UTC time encoding (M11) and the {@code mode} token of m7 are pinned by exact
 * string equality, so a new field must update these tests explicitly. The documents must
 * parse with {@link JsonTool} and never contain before-image content, connection data or
 * credentials.
 */
class TestMigrationPlanResultJson {

    private static final String QS = "default";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    // ------------------------------------------------------------------
    // plan golden: empty plan / key order / always-present keys
    // ------------------------------------------------------------------

    @Test
    void testEmptyPlanGoldenIsByteFixed() {
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(),
                MigrationPlanSummary.of(List.of(), MigrationOutOfOrderPolicy.DEFAULT, false),
                null, List.of());

        String json = result.toJson("plan", "plan", 0, ZONE);

        assertEquals("{\"schemaVersion\":1,\"querySpace\":\"default\",\"command\":\"plan\","
                + "\"mode\":\"plan\",\"dialect\":\"h2\",\"timeZone\":\"Asia/Shanghai\","
                + "\"success\":true,\"errorCode\":null,\"errorMessage\":null,\"exitCode\":0,"
                + "\"baselineVersion\":null,\"outOfOrderPolicy\":\"fail\","
                + "\"takeover\":{\"existingTables\":[],\"allowed\":false,\"unprovable\":false},"
                + "\"entries\":[],"
                + "\"summary\":{\"execute\":0,\"applied\":0,\"failed\":0,\"running\":0,"
                + "\"missing\":0,\"outOfOrder\":0,\"baseline\":0,\"ignored\":0,\"none\":0,"
                + "\"blocked\":0,\"attention\":0,\"changes\":0,\"statements\":0,\"rendered\":false},"
                + "\"problems\":[],\"errorCount\":0,\"warningCount\":0}", json);
        assertEquals(0, json.indexOf("{\"schemaVersion\""),
                "the key order is the golden order");
    }

    @Test
    void testMixedPlanGoldenEntryKeyOrderAndStatementShapes() {
        MigrationPreviewStatement ddl = MigrationPreviewStatement.of(
                new io.nop.db.migration.api.DdlStatement("c-create", "V1.0.0__a", 0,
                        io.nop.db.migration.api.DdlKind.CREATE_TABLE, null,
                        "CREATE TABLE t_a (id INTEGER)", List.of()),
                "V1.0.0__a", 0);
        MigrationPreviewStatement dml = MigrationPreviewStatement.of(
                new DmlStatement("INSERT INTO t_a (id) VALUES (?)", List.of("x", 1),
                        "c-insert", false), "V1.0.0__a", 1);
        MigrationChangePlan change = new MigrationChangePlan("c-create", "createTable", 0,
                ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT, Reversibility.EXACT,
                new MigrationGuardPlan(GuardKind.EXISTS, "createTable table=t_a"),
                new MigrationInverseSummary("drop-t-a", "dropTable", false, "NONE", null),
                List.of(MigrationRiskFlag.NONE), true, null, List.of(ddl));
        MigrationChangePlan insert = new MigrationChangePlan("c-insert", "insertData", 1,
                ReplayClass.NON_REPLAYABLE, Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL,
                MigrationGuardPlan.none(), null, List.of(MigrationRiskFlag.NON_REPLAYABLE),
                true, null, List.of(dml));
        MigrationPlanEntry entry = new MigrationPlanEntry("V1.0.0__a",
                MigrationInfoEntry.Type.VERSIONED, MigrationInfoState.PENDING, null, false,
                List.of(), MigrationPlanAction.EXECUTE, MigrationPlanReason.PENDING, true,
                true, false, "migration a", LocalDateTime.of(2026, 12, 24, 9, 0, 0),
                null, "chk", "v1", null, null, List.of(), List.of(),
                List.of(change, insert));
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(entry),
                MigrationPlanSummary.of(List.of(entry), MigrationOutOfOrderPolicy.DEFAULT, true),
                null, List.of());

        String json = result.toJson("plan", "plan", 0, ZONE);
        Map<String, Object> doc = parse(json);

        assertEquals(1, ((Number) doc.get("schemaVersion")).intValue());
        assertEquals("plan", doc.get("command"));
        assertEquals("plan", doc.get("mode"), "m7: mode replaces a dryRun boolean");
        assertEquals(Boolean.TRUE, doc.get("success"));
        assertEquals("Asia/Shanghai", doc.get("timeZone"), "M11: the zone is recorded");

        Map<?, ?> entryJson = (Map<?, ?>) ((List<?>) doc.get("entries")).get(0);
        assertEquals("2026-12-24T01:00:00Z", entryJson.get("installedOn"),
                "M11: the ledger wall-clock column is interpreted in the command zone "
                        + "and encoded in UTC");
        assertEquals(Boolean.FALSE, entryJson.get("wouldSkip"), "all keys are always present");
        assertNull(entryJson.get("equivalenceDomain"), "a plain plan entry has no domain");

        // the entry key order is pinned byte-wise (a new field must update this test)
        String entryPrefix = "\"version\":\"V1.0.0__a\",\"type\":\"VERSIONED\","
                + "\"state\":\"PENDING\",\"ledgerState\":null,\"applied\":false,\"flags\":[],"
                + "\"action\":\"EXECUTE\",\"reason\":\"PENDING\",\"selected\":true,"
                + "\"executable\":true,\"wouldSkip\":false,\"wouldMarkRan\":false,";
        assertTrue(json.contains(entryPrefix), json);

        List<?> changes = (List<?>) entryJson.get("changes");
        Map<?, ?> changeJson = (Map<?, ?>) changes.get(0);
        assertEquals("EXISTS", ((Map<?, ?>) changeJson.get("guard")).get("kind"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) changeJson.get("inverseSummary")).get("destructive"));
        assertEquals("NONE", ((Map<?, ?>) changeJson.get("inverseSummary")).get("beforeImage"),
                "the before-image field is the status token, never content");
        Map<?, ?> ddlJson = (Map<?, ?>) ((List<?>) changeJson.get("statements")).get(0);
        assertEquals("CREATE_TABLE", ddlJson.get("ddlKind"));
        assertEquals(List.of(), ddlJson.get("params"));
        Map<?, ?> dmlJson = (Map<?, ?>) ((List<?>) ((Map<?, ?>) changes.get(1))
                .get("statements")).get(0);
        assertEquals(List.of("x", 1), dmlJson.get("params"), "D9: the ordered binding values");
        assertEquals(Boolean.FALSE, dmlJson.get("unsafeLegacyWhere"));
    }

    @Test
    void testBlockedPlanCarriesTheJudgeProblemsOnlyOnce() {
        MigrationPlanEntry entry = entryWithProblems("V1.0.0__bad",
                List.of(MigrationProblemCode.CHECKSUM_MISMATCH));
        MigrationValidationResult validation = new MigrationValidationResult(QS,
                List.of(new MigrationProblem(MigrationProblemCode.CHECKSUM_MISMATCH,
                        MigrationProblem.Severity.ERROR, "V1.0.0__bad", "checksum mismatch",
                        "expected chk", MigrationProblem.Source.LEDGER,
                        List.of(RepairOption.Kind.ALIGN_CHECKSUM))),
                MigrationOutOfOrderPolicy.DEFAULT);
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(entry),
                MigrationPlanSummary.of(List.of(entry), MigrationOutOfOrderPolicy.DEFAULT, false),
                validation, List.of());

        Map<String, Object> doc = parse(result.toJson("plan", "plan", 1, ZONE));

        assertEquals(Boolean.FALSE, doc.get("success"));
        assertEquals(1, ((Number) doc.get("exitCode")).intValue());
        List<?> problems = (List<?>) doc.get("problems");
        assertEquals(1, problems.size());
        assertEquals("CHECKSUM_MISMATCH", ((Map<?, ?>) problems.get(0)).get("code"));
        assertEquals(List.of("CHECKSUM_MISMATCH"), entryJsonProblemCodes(doc),
                "the entry only references the code, the detail stays in problems");
        assertEquals(1, ((Number) doc.get("errorCount")).intValue());
        assertEquals(0, ((Number) doc.get("warningCount")).intValue());
    }

    private List<?> entryJsonProblemCodes(Map<String, Object> doc) {
        Map<?, ?> entry = (Map<?, ?>) ((List<?>) doc.get("entries")).get(0);
        return (List<?>) entry.get("problemCodes");
    }

    // ------------------------------------------------------------------
    // dry-run: same shape, mode only (m7)
    // ------------------------------------------------------------------

    @Test
    void testDryRunUsesTheSameShapeWithTheDryRunModeAndTheEquivalenceFields() {
        MigrationPlanEntry entry = entryWithProblems("V1.0.0__a", List.of())
                .withDryRunOutcome(false, true, MigrationEquivalenceDomain.IN, null);
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(entry),
                MigrationPlanSummary.of(List.of(entry), MigrationOutOfOrderPolicy.DEFAULT, false),
                null, List.of());

        Map<String, Object> doc = parse(result.toJson("migrate", "dry-run", 0, ZONE));

        assertEquals("migrate", doc.get("command"));
        assertEquals("dry-run", doc.get("mode"));
        assertFalse(doc.containsKey("dryRun"), "m7: no dryRun boolean anywhere");
        Map<?, ?> entryJson = (Map<?, ?>) ((List<?>) doc.get("entries")).get(0);
        assertEquals("IN", entryJson.get("equivalenceDomain"));
        assertNull(entryJson.get("equivalenceReason"));
        assertEquals(Boolean.TRUE, entryJson.get("wouldMarkRan"));
    }

    // ------------------------------------------------------------------
    // migrate result document: records, out-of-order summary, precheck
    // ------------------------------------------------------------------

    @Test
    void testMigrateResultGoldenAndUtcRecordTimes() {
        MigrationResult result = new MigrationResult();
        result.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        result.addOutOfOrderSkippedVersion("V0.9.0__late");
        MigrationRecord record = new MigrationRecord("V1.0.0__a", "migration a", "chk", 5, "tester");
        record.setType("VERSIONED");
        record.setChecksumVersion("v1");
        record.setAttempt(1);
        record.setAttemptKind("APPLY");
        record.setApplyAttempt(1);
        record.setInstalledOn(Date.from(java.time.Instant.parse("2026-12-24T01:00:00Z")));
        result.addRecord(record);
        result.addDiagnostic(new MigrationDiagnostic(MigrationDiagnostic.Severity.WARN,
                null, null, null, "unprovable probe"));
        MigrationValidationResult precheck = new MigrationValidationResult(QS, List.of(),
                MigrationOutOfOrderPolicy.IGNORE);
        result.setPrecheck(precheck);

        Map<String, Object> doc = parse(result.toJson(QS, "migrate", "apply", 0, ZONE));

        assertEquals("migrate", doc.get("command"));
        assertEquals("apply", doc.get("mode"));
        assertEquals(Boolean.TRUE, doc.get("success"));
        assertEquals(1, ((Number) doc.get("executedCount")).intValue());
        assertEquals(5L, ((Number) doc.get("totalExecutionTime")).longValue());
        assertEquals("ignore", doc.get("outOfOrderPolicy"));
        assertEquals(List.of(), doc.get("outOfOrderVersions"));
        assertEquals(List.of("V0.9.0__late"), doc.get("outOfOrderSkippedVersions"));
        assertEquals(List.of(), doc.get("baselineSkippedVersions"));
        assertEquals(QS, ((Map<?, ?>) doc.get("precheck")).get("querySpace"),
                "the precheck reuses the unchanged validate JSON shape");
        assertEquals("WARN", ((Map<?, ?>) ((List<?>) doc.get("diagnostics")).get(0)).get("severity"));

        Map<?, ?> recordJson = (Map<?, ?>) ((List<?>) doc.get("records")).get(0);
        assertEquals("2026-12-24T01:00:00Z", recordJson.get("installedOn"),
                "M11: a Date instant is formatted directly in UTC");
        assertEquals(Boolean.FALSE, recordJson.get("fake"));
        assertEquals("SUCCEEDED", recordJson.get("state"));
    }

    @Test
    void testRecordWithoutHistoryRowKeepsInstalledOnNull() {
        MigrationRecord record = new MigrationRecord();
        record.setVersion("V1.0.0__a");

        assertNull(recordJson(record).get("installedOn"),
                "a missing history row is null, never a fabricated time");
    }

    private Map<?, ?> recordJson(MigrationRecord record) {
        return record.toJsonMap();
    }

    // ------------------------------------------------------------------
    // rollback dry-run document (M5)
    // ------------------------------------------------------------------

    @Test
    void testRollbackDryRunGoldenReusesTheRollbackPlan() {
        RollbackPlan.Entry rollbackEntry = new RollbackPlan.Entry("V1.0.0__a", 1, 0,
                "c-create", "createTable", "SUCCEEDED", "drop-t-a", "dropTable",
                false, "NONE", null);
        RollbackPlan plan = new RollbackPlan(List.of(rollbackEntry), List.of(),
                List.of("baseline row V0 is excluded"));

        Map<String, Object> doc = parse(plan.toJson(QS, 0));

        assertEquals("rollback", doc.get("command"));
        assertEquals("rollback-dry-run", doc.get("mode"));
        assertEquals(Boolean.TRUE, doc.get("executable"));
        assertEquals(List.of("baseline row V0 is excluded"), doc.get("notes"));
        assertEquals(List.of(), doc.get("findings"));
        Map<?, ?> entryJson = (Map<?, ?>) ((List<?>) doc.get("entries")).get(0);
        assertEquals("c-create", entryJson.get("forwardChangeId"));
        assertEquals("dropTable", entryJson.get("inverseChangeType"));
        assertEquals(Boolean.FALSE, entryJson.get("destructive"));
        assertEquals("NONE", entryJson.get("beforeImageStatus"),
                "the before-image field is the status token, never content");
        assertNull(entryJson.get("problem"));
    }

    // ------------------------------------------------------------------
    // no leakage, parseability, mode token
    // ------------------------------------------------------------------

    @Test
    void testNoDocumentContainsBeforeImageContentConnectionDataOrDryRunBoolean() {
        MigrationPlanResult plan = planWithEverything();
        MigrationResult result = new MigrationResult();
        result.setErrorMessage("boom");
        RollbackPlan rollback = new RollbackPlan(List.of(new RollbackPlan.Entry("V1.0.0__a",
                1, 0, "c-create", "createTable", "SUCCEEDED", "drop-t-a", "dropTable",
                true, "CAPTURED", null)), List.of());

        String all = plan.toJson("plan", "plan", 0, ZONE)
                + result.toJson(QS, "migrate", "apply", 1, ZONE)
                + rollback.toJson(QS, 0);

        assertFalse(all.contains("dryRun"), "m7: the mode token replaces the boolean");
        assertFalse(all.toLowerCase().contains("jdbc"));
        assertFalse(all.toLowerCase().contains("password"));
        assertFalse(all.contains("before_image_content"), "no before-image content column");
        for (String json : List.of(plan.toJson("plan", "plan", 0, ZONE),
                result.toJson(QS, "migrate", "apply", 1, ZONE), rollback.toJson(QS, 0))) {
            parse(json);
        }
    }

    private MigrationPlanResult planWithEverything() {
        MigrationChangePlan change = new MigrationChangePlan("c-create", "createTable", 0,
                ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT, Reversibility.EXACT,
                MigrationGuardPlan.none(), null, List.of(MigrationRiskFlag.NONE));
        MigrationPlanEntry entry = entryWithProblems("V1.0.0__a", List.of());
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(entry),
                MigrationPlanSummary.of(List.of(entry), MigrationOutOfOrderPolicy.DEFAULT, true),
                null, List.of());
        return result.withBaselineVersion("V0.9.0")
                .withTakeover(new MigrationTakeoverView(List.of("t_legacy"), true, false));
    }

    // ------------------------------------------------------------------
    // boundaries: zero migrations / no ledger / several querySpaces
    // ------------------------------------------------------------------

    @Test
    void testBoundaryShapesAreStable() {
        // zero migrations (an empty resolved set on an existing empty ledger)
        MigrationPlanResult empty = new MigrationPlanResult(QS, "h2", List.of(),
                MigrationPlanSummary.of(List.of(), MigrationOutOfOrderPolicy.DEFAULT, false),
                null, List.of());
        Map<String, Object> emptyDoc = parse(empty.toJson("plan", "plan", 0, ZONE));
        assertEquals(List.of(), emptyDoc.get("entries"));

        // a directly built result has no judge run: the problems list still exists
        assertEquals(List.of(), emptyDoc.get("problems"));
        assertEquals("fail", emptyDoc.get("outOfOrderPolicy"));

        // several querySpaces: one document line each, in the execution order
        MigrationPlanResult other = new MigrationPlanResult("other", "h2", List.of(),
                MigrationPlanSummary.of(List.of(), MigrationOutOfOrderPolicy.DEFAULT, false),
                null, List.of());
        String line1 = empty.toJson("plan", "plan", 0, ZONE);
        String line2 = other.toJson("plan", "plan", 0, ZONE);
        String stdout = line1 + "\n" + line2 + "\n";
        List<String> querySpaces = new ArrayList<>();
        for (String line : stdout.split("\n")) {
            Map<String, Object> doc = parse(line);
            querySpaces.add((String) doc.get("querySpace"));
        }
        assertEquals(List.of("default", "other"), querySpaces,
                "the document order follows the querySpace execution order");
    }

    // ------------------------------------------------------------------
    // failure document shape (M6) - the command layer builds it; the fixed
    // key set is pinned here at model level through the same helper contract
    // ------------------------------------------------------------------

    @Test
    void testResultTypeFailureExposesAnErrorCodeForTheFailureDocument() {
        MigrationResult result = new MigrationResult();
        MigrationRecord failed = new MigrationRecord();
        failed.setVersion("V1.0.0__boom");
        failed.setSuccess(false);
        failed.setErrorCode("ERR_DB_MIGRATION_UNIT_FAILED");
        failed.setErrorMessage("update failed");
        result.addRecord(failed);

        assertTrue(!result.isSuccess());
        assertEquals("ERR_DB_MIGRATION_UNIT_FAILED", result.getErrorCode(),
                "the failure document needs a non-empty errorCode (M6)");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    private static MigrationPlanEntry entryWithProblems(String version,
                                                        List<MigrationProblemCode> problems) {
        return new MigrationPlanEntry(version, MigrationInfoEntry.Type.VERSIONED,
                MigrationInfoState.PENDING, null, false, List.of(), MigrationPlanAction.EXECUTE,
                MigrationPlanReason.PENDING, true, true, false, "migration " + version, null,
                null, null, null, null, null, problems, List.of(), List.of());
    }
}
