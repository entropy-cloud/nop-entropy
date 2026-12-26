/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architecture gate A-DIALECT: no branch on a dialect <em>name</em>.
 *
 * <p>A finding is one (file, code unit) pair carrying the sorted set of normalized
 * dialect-name expressions found in that unit:
 * {@code call:<receiver>.getName()}, {@code literal:<name>},
 * {@code set:<symbol>{<sorted members>}} and {@code case:<name>}. Entries are keyed by
 * file + unit + expression set, never by line number, so drifting line numbers do not
 * break the ratchet.
 *
 * <p>Three buckets: {@code ALLOWED_BY_DESIGN} (exactly frozen; adding one requires a spec
 * change and a lead decision), {@code DEBT} (exactly frozen, owned by WI16, only shrinks)
 * and everything else is forbidden. Both frozen maps are asserted with set equality, so a
 * new branch, a changed set member and a whitelist entry that no longer matches all fail.
 * {@code DEBT} is recorded as two file-level records (the plan's count) whose per-unit
 * expression maps are exact: this is not a whole-file exemption, because any new unit or
 * expression in a debt file fails.
 *
 * <p>Red proofs run on synthetic trees in {@code @TempDir}: a new {@code case "db2"}, a new
 * set member, a new {@code getName()} call, a removed whitelist entry and a debt entry
 * without an owner. The shared workspace is never mutated.
 */
class TestDialectNameBranchBoundary {

    /** Registered dialect names from {@code 03-dialect-and-ddl.md}; "default" is a querySpace. */
    static final Set<String> DIALECT_NAMES = Set.of(
            "h2", "h2gis", "mysql", "mysql5.7", "mariadb", "oracle", "oracle-reverse",
            "postgresql", "postgis", "mssql", "duckdb", "db2", "dm", "es", "tdengine");

    /** Only these set symbols are snapshotted as {@code set:<symbol>{members}}. */
    static final Set<String> SET_SYMBOLS = Set.of("MYSQL_LIKE", "POSTGRES_LIKE", "SUPPORTED_DIALECTS");

    private static final String DDL_SPEC = "03-dialect-and-ddl.md §7.1/§9";
    private static final String VISION_SPEC = "00-vision.md A2";

    static final Map<String, GateEntry> ALLOWED_BY_DESIGN = allowed();

    static final Map<String, DebtEntry> DEBT = debt();

    @Test
    void testNoUnregisteredDialectNameBranch() throws Exception {
        ScanResult result = scan(TestZeroBareJdbcSourceScan.realSourceRoot());

        assertCoverage(result);
        assertRegistry(result.findings);
    }

    @Test
    void testSyntheticNewSwitchCaseFails() throws Exception {
        Map<String, Set<String>> findings = scanSynthetic("""
                package io.nop.db.migration.render;

                import io.nop.dao.dialect.IDialect;

                class Fixture {
                    String pick(IDialect dialect) {
                        String name = dialect.getName();
                        switch (name) {
                            case "db2":
                                return "db2";
                            default:
                                return name;
                        }
                    }
                }
                """);

        AssertionError error = assertThrows(AssertionError.class,
                () -> assertRegistryAgainst(findings, ALLOWED_BY_DESIGN, DEBT));
        assertTrue(error.getMessage().contains("case:db2"), error.getMessage());
    }

    @Test
    void testSyntheticNewSetMemberFails() throws Exception {
        Map<String, Set<String>> findings = scanSynthetic("""
                package io.nop.db.migration.render;

                import java.util.Set;

                class Fixture {
                    private static final Set<String> MYSQL_LIKE = Set.of("mysql", "db2");

                    boolean like(String name) {
                        return MYSQL_LIKE.contains(name);
                    }
                }
                """);

        AssertionError error = assertThrows(AssertionError.class,
                () -> assertRegistryAgainst(findings, ALLOWED_BY_DESIGN, DEBT));
        assertTrue(error.getMessage().contains("set:MYSQL_LIKE{db2,mysql}"), error.getMessage());
    }

    @Test
    void testSyntheticNewGetNameCallFails() throws Exception {
        Map<String, Set<String>> findings = scanSynthetic("""
                package io.nop.db.migration.render;

                import io.nop.dao.dialect.IDialect;

                class Fixture {
                    String pick(IDialect dialect) {
                        return dialect.getName();
                    }
                }
                """);

        AssertionError error = assertThrows(AssertionError.class,
                () -> assertRegistryAgainst(findings, ALLOWED_BY_DESIGN, DEBT));
        assertTrue(error.getMessage().contains("call:dialect.getName()"), error.getMessage());
    }

    @Test
    void testRemovingAStillMatchingWhitelistEntryFails() throws Exception {
        ScanResult result = scan(TestZeroBareJdbcSourceScan.realSourceRoot());
        Map<String, GateEntry> shrunk = new LinkedHashMap<>(ALLOWED_BY_DESIGN);
        shrunk.remove("core/LockSqlTemplates.java#<init>/2");

        AssertionError error = assertThrows(AssertionError.class,
                () -> assertRegistryAgainst(result.findings, shrunk, DEBT));
        assertTrue(error.getMessage().contains("core/LockSqlTemplates.java#<init>/2"),
                error.getMessage());
    }

    @Test
    void testDebtEntryRequiresAnOwnerAndAReason() {
        DebtEntry ownerless = new DebtEntry("", "reason", Map.of("family", Set.of("case:h2")));
        DebtEntry reasonless = new DebtEntry("WI16", "  ", Map.of("family", Set.of("case:h2")));
        DebtEntry empty = new DebtEntry("WI16", "reason", Map.of());

        assertFalse(validateRegistry(ALLOWED_BY_DESIGN, Map.of("executor/DdlSyntax.java", ownerless))
                .isEmpty());
        assertFalse(validateRegistry(ALLOWED_BY_DESIGN, Map.of("executor/DdlSyntax.java", reasonless))
                .isEmpty());
        assertFalse(validateRegistry(ALLOWED_BY_DESIGN, Map.of("executor/DdlSyntax.java", empty))
                .isEmpty());
    }

    @Test
    void testCoverageFailsForAnEmptyTree(@TempDir Path emptyDir) throws Exception {
        ScanResult empty = scan(emptyDir);

        assertEquals(0, empty.files.size());
        assertThrows(AssertionError.class, () -> assertCoverage(empty));
    }

    // ------------------------------------------------------------------
    // Registry
    // ------------------------------------------------------------------

    private static Map<String, GateEntry> allowed() {
        Map<String, GateEntry> map = new LinkedHashMap<>();
        map.put("core/LockSqlTemplates.java#<init>/2", new GateEntry(
                "template existence selection: an optional lock_<dialect>.xlib override",
                DDL_SPEC + "; " + VISION_SPEC, Set.of("call:dialect.getName()")));
        map.put("core/MigrationTransactionCoordinator.java#resolveDialect", new GateEntry(
                "dialect consistency check: a mismatch is rejected with a typed error",
                "01-architecture-baseline.md §7.2", Set.of(
                        "call:contextDialect.getName()", "call:resolved.getName()")));
        map.put("core/MigrationTransactionCoordinator.java#dialectName", new GateEntry(
                "lock/txnGroup identity evidence, not a syntax branch",
                "01-architecture-baseline.md §7.1", Set.of("call:resolved.getName()")));
        map.put("core/MigrationEngine.java#doPlan", new GateEntry(
                "plan-result identity evidence: the plan header reports the dialect name, not a syntax branch",
                "01-architecture-baseline.md §5.2; 2676-wi14 D5 (lead 2026-12-24)",
                Set.of("call:dialect.getName()")));
        map.put("core/MigrationEngine.java#doMigrateDryRun", new GateEntry(
                "plan-result identity evidence: the dry-run header reports the dialect name, not a syntax branch",
                "01-architecture-baseline.md §5.2; 2676-wi14 D5 (lead 2026-12-24)",
                Set.of("call:dialect.getName()")));
        map.put("ledger/MigrationLedgerUpgrade.java#dialectUnsupported", new GateEntry(
                "diagnostic error parameter on the unsupported-capability error",
                "01-architecture-baseline.md §8", Set.of("call:dialect.getName()")));
        map.put("precondition/PreconditionJdbcAccess.java#exists", new GateEntry(
                "diagnostic error parameter when a metadata capability is unsupported",
                "01-architecture-baseline.md §8", Set.of("call:dialect.getName()")));
        map.put("precondition/DbmsChecker.java#check", new GateEntry(
                "user-declared dbms selector comparison, not a syntax branch",
                DDL_SPEC + "; 02-migration-model.md §八", Set.of("call:dialect.getName()")));
        map.put("render/RenderSupport.java#dialectUnsupported", new GateEntry(
                "diagnostic error parameter on the unified capability error",
                "01-architecture-baseline.md §8", Set.of("call:context.getDialect().getName()")));
        map.put("render/SqlChangeHandler.java#getSqlForDialect", new GateEntry(
                "user-declared dbSpecific SQL variant selection, not a built-in branch",
                DDL_SPEC, Set.of("call:dialect.getName()")));
        map.put("render/DbTypeFilterHandler.java#render", new GateEntry(
                "user-declared dbTypeFilter selection, not a built-in branch",
                DDL_SPEC, Set.of("call:context.getDialect().getName()")));
        map.put("DbTypeNames.java#normalizeDbType", new GateEntry(
                "user dbType normalization (sqlserver -> mssql), the only name-literal site",
                DDL_SPEC, Set.of("literal:mssql")));
        return map;
    }

    private static Map<String, DebtEntry> debt() {
        Map<String, DebtEntry> map = new LinkedHashMap<>();
        Map<String, Set<String>> ddlSyntax = new LinkedHashMap<>();
        ddlSyntax.put("field:FAMILY_MYSQL", Set.of("literal:mysql"));
        ddlSyntax.put("field:FAMILY_ORACLE", Set.of("literal:oracle"));
        ddlSyntax.put("field:FAMILY_MSSQL", Set.of("literal:mssql"));
        ddlSyntax.put("field:FAMILY_H2", Set.of("literal:h2"));
        ddlSyntax.put("field:MYSQL_LIKE", Set.of("set:MYSQL_LIKE{mariadb,mysql,mysql5.7}"));
        ddlSyntax.put("field:POSTGRES_LIKE", Set.of("set:POSTGRES_LIKE{postgis,postgresql}"));
        ddlSyntax.put("family", Set.of(
                "call:dialect.getName()", "case:h2", "case:h2gis", "case:mssql", "case:oracle",
                "set:MYSQL_LIKE{mariadb,mysql,mysql5.7}", "set:POSTGRES_LIKE{postgis,postgresql}"));
        map.put("executor/DdlSyntax.java", new DebtEntry("WI16",
                "dialect-family DDL syntax selection; 03-dialect-and-ddl.md §9 rejects "
                        + "getName() family branches; WI16 replaces them with dialect capability bits",
                ddlSyntax));

        Map<String, Set<String>> renameColumn = new LinkedHashMap<>();
        renameColumn.put("field:SUPPORTED_DIALECTS", Set.of(
                "set:SUPPORTED_DIALECTS{duckdb,h2,mariadb,mysql,oracle,postgresql}"));
        renameColumn.put("checkDialectSupported", Set.of(
                "call:dialect.getName()",
                "set:SUPPORTED_DIALECTS{duckdb,h2,mariadb,mysql,oracle,postgresql}"));
        map.put("render/RenameColumnHandler.java", new DebtEntry("WI16",
                "dialect capability decision by exact name; 00-vision.md A2 requires capability bits; "
                        + "WI16 replaces it",
                renameColumn));

        Map<String, Set<String>> alterColumn = new LinkedHashMap<>();
        alterColumn.put("field:FULL_DEFINITION_DIALECT_PREFIXES", Set.of(
                "literal:mariadb", "literal:mssql", "literal:mysql", "literal:oracle"));
        alterColumn.put("isFullDefinitionDialect", Set.of("call:dialect.getName()"));
        map.put("render/AlterColumnHandler.java", new DebtEntry("WI16",
                "F3 (plan 2677 Phase 3) residual family dispatch: the full-definition alterColumn "
                        + "behavior check runs pre-render by exact-name prefixes; plan D7 registers "
                        + "it as WI16 input (dialect capability bit)",
                alterColumn));
        return map;
    }

    static void assertRegistry(Map<String, Set<String>> findings) {
        assertRegistryAgainst(findings, ALLOWED_BY_DESIGN, DEBT);
    }

    static void assertRegistryAgainst(Map<String, Set<String>> findings,
                                      Map<String, GateEntry> allowed,
                                      Map<String, DebtEntry> debt) {
        List<String> problems = new ArrayList<>(validateRegistry(allowed, debt));
        Set<String> allowedKeys = allowed.keySet();

        for (Map.Entry<String, GateEntry> entry : allowed.entrySet()) {
            Set<String> actual = findings.get(entry.getKey());
            if (actual == null) {
                problems.add("whitelisted dialect-name branch no longer matches: " + entry.getKey()
                        + " (delete the whitelist entry when the branch is fixed)");
            } else if (!actual.equals(entry.getValue().expressions())) {
                problems.add("dialect-name expressions changed for " + entry.getKey()
                        + ": expected=" + entry.getValue().expressions() + " actual=" + actual);
            }
        }

        for (Map.Entry<String, Set<String>> finding : findings.entrySet()) {
            String key = finding.getKey();
            if (allowedKeys.contains(key)) {
                continue;
            }
            int index = key.indexOf('#');
            String file = index < 0 ? key : key.substring(0, index);
            String unit = index < 0 ? "" : key.substring(index + 1);
            DebtEntry debtEntry = debt.get(file);
            if (debtEntry == null) {
                problems.add("unclassified dialect-name branch " + key + " -> " + finding.getValue());
                continue;
            }
            Set<String> expected = debtEntry.expressions().get(unit);
            if (expected == null) {
                problems.add("unit is not registered in the debt entry: " + key
                        + " -> " + finding.getValue());
            } else if (!expected.equals(finding.getValue())) {
                problems.add("debt expressions changed for " + key
                        + ": expected=" + expected + " actual=" + finding.getValue());
            }
        }

        for (Map.Entry<String, DebtEntry> entry : debt.entrySet()) {
            for (Map.Entry<String, Set<String>> unit : entry.getValue().expressions().entrySet()) {
                String key = entry.getKey() + "#" + unit.getKey();
                if (!findings.containsKey(key)) {
                    problems.add("debt entry no longer matches (delete it when the debt is paid): "
                            + key);
                }
            }
        }

        assertTrue(problems.isEmpty(),
                "dialect-name branch boundary violated:\n" + String.join("\n", problems));
    }

    static List<String> validateRegistry(Map<String, GateEntry> allowed,
                                         Map<String, DebtEntry> debt) {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, GateEntry> entry : allowed.entrySet()) {
            if (entry.getValue().reason() == null || entry.getValue().reason().trim().isEmpty()) {
                problems.add("allowed entry without a reason: " + entry.getKey());
            }
            if (entry.getValue().spec() == null || entry.getValue().spec().trim().isEmpty()) {
                problems.add("allowed entry without a spec reference: " + entry.getKey());
            }
            if (entry.getValue().expressions().isEmpty()) {
                problems.add("allowed entry without expressions: " + entry.getKey());
            }
            if (debt.keySet().stream().anyMatch(entry.getKey()::startsWith)) {
                problems.add("file appears in both allowed and debt buckets: " + entry.getKey());
            }
        }
        for (Map.Entry<String, DebtEntry> entry : debt.entrySet()) {
            if (entry.getValue().owner() == null || entry.getValue().owner().trim().isEmpty()) {
                problems.add("debt entry without an owner: " + entry.getKey());
            }
            if (entry.getValue().reason() == null || entry.getValue().reason().trim().isEmpty()) {
                problems.add("debt entry without a reason: " + entry.getKey());
            }
            if (entry.getValue().expressions().isEmpty()) {
                problems.add("debt entry without expressions: " + entry.getKey());
            }
        }
        return problems;
    }

    // ------------------------------------------------------------------
    // Coverage / wiring
    // ------------------------------------------------------------------

    static void assertCoverage(ScanResult result) {
        assertFalse(result.files.isEmpty(), "the gate scanned no files under " + result.root);
        assertTrue(result.files.size() >= 200,
                "the gate must scan the whole main source tree, but saw only " + result.files.size()
                        + " files under " + result.root);
        assertEquals(longCount(result.root), result.files.size());
        assertTrue(result.findings.size() >= ALLOWED_BY_DESIGN.size(),
                "the gate found fewer branches than the frozen whitelist: " + result.findings.keySet());
        assertTrue(result.findings.containsKey("executor/DdlSyntax.java#family"),
                "the known DdlSyntax debt must be observable; findings=" + result.findings.keySet());
        assertTrue(result.findings.containsKey("render/RenameColumnHandler.java#checkDialectSupported"),
                "the known RenameColumnHandler debt must be observable; findings=" + result.findings.keySet());
        for (String allowed : ALLOWED_BY_DESIGN.keySet()) {
            assertTrue(result.findings.containsKey(allowed),
                    "whitelisted branch must be observable: " + allowed);
        }
    }

    private static long longCount(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .count();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------
    // Scanner
    // ------------------------------------------------------------------

    static Map<String, Set<String>> scanSynthetic(String source) throws IOException {
        Path root = Files.createTempDirectory("wi10-dialect-fixture");
        try {
            Path file = root.resolve("io/nop/db/migration/render/Fixture.java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, source, StandardCharsets.UTF_8);
            return scan(root).findings;
        } finally {
            deleteRecursively(root);
        }
    }

    static ScanResult scan(Path root) throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.walk(root)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }

        Map<String, Set<String>> findings = new TreeMap<>();
        for (Path file : files) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            String masked = TestZeroBareJdbcSourceScan.mask(source);
            scanFile(moduleRelative(file), source, masked, findings);
        }
        return new ScanResult(root, files, findings);
    }

    /** Keys are module-package relative ({@code core/Foo.java}), never absolute or line based. */
    static String moduleRelative(Path file) {
        String text = file.toString().replace('\\', '/');
        String prefix = "io/nop/db/migration/";
        int index = text.indexOf(prefix);
        return index < 0 ? text : text.substring(index + prefix.length());
    }

    private static void scanFile(String relative, String source, String masked,
                                 Map<String, Set<String>> findings) {
        List<Unit> units = parseUnits(masked);
        disambiguate(units);
        List<Literal> literals = liveStringLiterals(source);
        Map<Span, String> setSpans = setInitializerSpans(masked);
        Map<String, Set<String>> sets = setInitializers(setSpans, literals);
        Set<Span> setRanges = setSpans.keySet();
        Set<String> dialectTypedNames = dialectTypedNames(masked);

        for (Unit unit : units) {
            Set<String> expressions = new TreeSet<>();

            Matcher nameCall = Pattern.compile("\\.\\s*getName\\s*\\(\\s*\\)").matcher(unit.text());
            while (nameCall.find()) {
                int dot = unit.start() + nameCall.start();
                String receiver = normalizeReceiver(masked, dot);
                if (receiver != null && isDialectReceiver(receiver, dialectTypedNames)) {
                    expressions.add("call:" + receiver + ".getName()");
                }
            }

            for (Literal literal : literals) {
                if (literal.start() < unit.start() || literal.end() > unit.end()) {
                    continue;
                }
                if (insideAny(setRanges, literal.start())) {
                    continue;
                }
                String value = literal.content().trim().toLowerCase(Locale.ROOT);
                if (!DIALECT_NAMES.contains(value)) {
                    continue;
                }
                if (isCaseLabel(masked, literal.start())) {
                    expressions.add("case:" + value);
                } else {
                    expressions.add("literal:" + value);
                }
            }

            for (Map.Entry<String, Set<String>> set : sets.entrySet()) {
                if (containsWord(unit.text(), set.getKey())) {
                    expressions.add("set:" + set.getKey() + "{"
                            + String.join(",", new TreeSet<>(set.getValue())) + "}");
                }
            }

            if (!expressions.isEmpty()) {
                findings.put(relative + "#" + unit.name(), expressions);
            }
        }
    }

    private static boolean isDialectReceiver(String receiver, Set<String> dialectTypedNames) {
        if (receiver.toLowerCase(Locale.ROOT).contains("dialect")) {
            return true;
        }
        int end = receiver.length();
        for (int i = 0; i < receiver.length(); i++) {
            char c = receiver.charAt(i);
            if (!Character.isJavaIdentifierPart(c)) {
                end = i;
                break;
            }
        }
        return dialectTypedNames.contains(receiver.substring(0, end));
    }

    private static Set<String> dialectTypedNames(String masked) {
        Set<String> names = new LinkedHashSet<>();
        Matcher declared = Pattern.compile("\\bIDialect\\s+([A-Za-z_$][\\w$]*)").matcher(masked);
        while (declared.find()) {
            names.add(declared.group(1));
        }
        Matcher assigned = Pattern.compile(
                "([A-Za-z_$][\\w$]*)\\s*=\\s*[^;]*?\\b(?:getDialect|getDialectForQuerySpace|resolveDialect)\\s*\\(")
                .matcher(masked);
        while (assigned.find()) {
            names.add(assigned.group(1));
        }
        return names;
    }

    private static String normalizeReceiver(String masked, int dot) {
        int p = dot - 1;
        while (p >= 0 && Character.isWhitespace(masked.charAt(p))) {
            p--;
        }
        if (p < 0) {
            return null;
        }
        int start;
        if (masked.charAt(p) == ')') {
            int open = matchingOpenParen(masked, p);
            if (open < 0) {
                return null;
            }
            int q = open - 1;
            while (q >= 0 && Character.isWhitespace(masked.charAt(q))) {
                q--;
            }
            start = q;
            while (start >= 0 && (Character.isJavaIdentifierPart(masked.charAt(start))
                    || masked.charAt(start) == '.')) {
                start--;
            }
            start++;
        } else {
            start = p;
            while (start >= 0 && (Character.isJavaIdentifierPart(masked.charAt(start))
                    || masked.charAt(start) == '.')) {
                start--;
            }
            start++;
        }
        String receiver = masked.substring(start, p + 1).replaceAll("\\s+", "");
        if (receiver.startsWith("this.")) {
            receiver = receiver.substring("this.".length());
        }
        return receiver.isEmpty() ? null : receiver;
    }

    private static int matchingOpenParen(String text, int close) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean isCaseLabel(String masked, int literalStart) {
        int i = literalStart - 1;
        while (i >= 0 && Character.isWhitespace(masked.charAt(i))) {
            i--;
        }
        int end = i + 1;
        while (i >= 0 && Character.isJavaIdentifierPart(masked.charAt(i))) {
            i--;
        }
        return masked.substring(i + 1, end).equals("case");
    }

    private static boolean containsWord(String text, String word) {
        Matcher matcher = Pattern.compile("\\b" + Pattern.quote(word) + "\\b").matcher(text);
        return matcher.find();
    }

    private static boolean insideAny(Set<Span> ranges, int position) {
        for (Span range : ranges) {
            if (position >= range.start() && position < range.end()) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Set<String>> setInitializers(Map<Span, String> spans,
                                                            List<Literal> literals) {
        Map<String, Set<String>> sets = new LinkedHashMap<>();
        for (Map.Entry<Span, String> entry : spans.entrySet()) {
            String symbol = entry.getValue();
            Set<String> members = new TreeSet<>();
            for (Literal literal : literals) {
                if (literal.start() > entry.getKey().start()
                        && literal.start() < entry.getKey().end()) {
                    members.add(literal.content().trim().toLowerCase(Locale.ROOT));
                }
            }
            sets.put(symbol, members);
        }
        return sets;
    }

    private static Map<Span, String> setInitializerSpans(String masked) {
        Map<Span, String> spans = new LinkedHashMap<>();
        Matcher matcher = Pattern.compile(
                "\\b([A-Za-z_$][\\w$]*)\\s*=\\s*(?:Set|List|Collections)\\.of\\s*\\(").matcher(masked);
        while (matcher.find()) {
            if (!SET_SYMBOLS.contains(matcher.group(1))) {
                continue;
            }
            int open = masked.indexOf('(', matcher.start());
            int close = matchingCloseParen(masked, open);
            if (close > open) {
                spans.put(new Span(open, close), matcher.group(1));
            }
        }
        return spans;
    }

    record Span(int start, int end) {
    }

    private static int matchingCloseParen(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // Units
    // ------------------------------------------------------------------

    private enum Kind { TYPE, METHOD, OTHER }

    private static final class Scope {
        final Kind kind;
        final String name;
        final int arity;
        int start;

        Scope(Kind kind, String name) {
            this(kind, name, 0);
        }

        Scope(Kind kind, String name, int arity) {
            this.kind = kind;
            this.name = name;
            this.arity = arity;
        }
    }

    private static final class Unit {
        String name;
        final String baseName;
        final int arity;
        final String text;
        final int start;
        final int end;

        Unit(String baseName, int arity, String text, int start, int end) {
            this.baseName = baseName;
            this.arity = arity;
            this.name = baseName;
            this.text = text;
            this.start = start;
            this.end = end;
        }

        String name() {
            return name;
        }

        String text() {
            return text;
        }

        int start() {
            return start;
        }

        int end() {
            return end;
        }
    }

    private static List<Unit> parseUnits(String masked) {
        List<Unit> units = new ArrayList<>();
        Deque<Scope> scopes = new ArrayDeque<>();
        int statementStart = 0;
        for (int i = 0; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == '{') {
                String header = masked.substring(statementStart, i);
                Scope scope = classify(header, scopes);
                scope.start = i + 1;
                scopes.push(scope);
                statementStart = i + 1;
            } else if (c == '}') {
                if (!scopes.isEmpty()) {
                    Scope scope = scopes.pop();
                    if (scope.kind == Kind.METHOD) {
                        units.add(new Unit(scope.name, scope.arity, masked.substring(scope.start, i),
                                scope.start, i));
                    }
                }
                statementStart = i + 1;
            } else if (c == ';') {
                String header = masked.substring(statementStart, i);
                if (!scopes.isEmpty() && scopes.peek().kind == Kind.TYPE) {
                    String field = fieldName(header);
                    if (field != null) {
                        units.add(new Unit("field:" + field, 0, header, statementStart, i));
                    }
                }
                statementStart = i + 1;
            }
        }
        return units;
    }

    private static Scope classify(String rawHeader, Deque<Scope> scopes) {
        String header = stripAnnotations(rawHeader.trim());
        if (header.isEmpty() || header.contains("->") || header.contains("=")) {
            return new Scope(Kind.OTHER, "block");
        }
        Matcher type = Pattern.compile(
                "\\b(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)").matcher(header);
        if (type.find()) {
            return new Scope(Kind.TYPE, type.group(1));
        }
        Matcher method = Pattern.compile(
                "([A-Za-z_$][\\w$]*)\\s*\\([^;{}]*\\)\\s*(?:throws\\s+[\\w$.,\\s]+)?$").matcher(header);
        if (method.find()) {
            String name = method.group(1);
            if (Set.of("if", "for", "while", "switch", "catch", "synchronized", "try", "else", "do",
                    "assert", "return", "new").contains(name)) {
                return new Scope(Kind.OTHER, "block");
            }
            String enclosing = null;
            for (Scope scope : scopes) {
                if (scope.kind == Kind.TYPE) {
                    enclosing = scope.name;
                    break;
                }
            }
            if (enclosing != null && enclosing.equals(name)) {
                name = "<init>";
            }
            return new Scope(Kind.METHOD, name, parameterArity(header));
        }
        return new Scope(Kind.OTHER, "block");
    }

    private static String stripAnnotations(String header) {
        String text = header;
        while (text.startsWith("@")) {
            int i = 1;
            while (i < text.length() && (Character.isJavaIdentifierPart(text.charAt(i))
                    || text.charAt(i) == '.')) {
                i++;
            }
            while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            if (i < text.length() && text.charAt(i) == '(') {
                int depth = 0;
                for (; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c == '(') {
                        depth++;
                    } else if (c == ')') {
                        depth--;
                        if (depth == 0) {
                            i++;
                            break;
                        }
                    }
                }
            }
            text = text.substring(i).trim();
        }
        return text;
    }

    private static String fieldName(String header) {
        String text = stripAnnotations(header.trim());
        Matcher assigned = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*=").matcher(text);
        String name = null;
        while (assigned.find()) {
            name = assigned.group(1);
        }
        if (name != null) {
            return name;
        }
        Matcher declared = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*$").matcher(text);
        return declared.find() ? declared.group(1) : null;
    }

    private static void disambiguate(List<Unit> units) {
        Map<String, Long> counts = units.stream()
                .collect(Collectors.groupingBy(unit -> unit.baseName, Collectors.counting()));
        Map<String, Integer> seen = new HashMap<>();
        for (Unit unit : units) {
            if (counts.get(unit.baseName) > 1) {
                String candidate = unit.baseName + "/" + unit.arity;
                int ordinal = seen.merge(candidate, 1, Integer::sum);
                unit.name = ordinal == 1 ? candidate : candidate + "#" + ordinal;
            }
        }
    }

    private static int parameterArity(String header) {
        int close = header.lastIndexOf(')');
        if (close < 0) {
            return 0;
        }
        int open = matchingOpenParen(header, close);
        if (open < 0) {
            return 0;
        }
        String parameters = header.substring(open + 1, close);
        int depth = 0;
        int commas = 0;
        boolean content = false;
        for (int i = 0; i < parameters.length(); i++) {
            char c = parameters.charAt(i);
            if (c == '<' || c == '(' || c == '[') {
                depth++;
            } else if (c == '>' || c == ')' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                commas++;
            } else if (depth == 0 && !Character.isWhitespace(c)) {
                content = true;
            }
        }
        return content ? commas + 1 : 0;
    }

    // ------------------------------------------------------------------
    // String literals
    // ------------------------------------------------------------------

    record Literal(int start, int end, String content) {
    }

    static List<Literal> liveStringLiterals(String source) {
        List<Literal> literals = new ArrayList<>();
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            char next = i + 1 < n ? source.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                i += 2;
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i + 1 < n && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i += 2;
            } else if (c == '"' && next == '"' && i + 2 < n && source.charAt(i + 2) == '"') {
                int start = i;
                i += 3;
                StringBuilder content = new StringBuilder();
                while (i < n) {
                    if (source.charAt(i) == '\\' && i + 1 < n) {
                        content.append(unescape(source, i));
                        i += 2;
                    } else if (source.charAt(i) == '"' && i + 2 < n
                            && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                        i += 3;
                        break;
                    } else {
                        content.append(source.charAt(i));
                        i++;
                    }
                }
                literals.add(new Literal(start, i, content.toString()));
            } else if (c == '"') {
                int start = i;
                i++;
                StringBuilder content = new StringBuilder();
                while (i < n) {
                    char d = source.charAt(i);
                    if (d == '\\' && i + 1 < n) {
                        content.append(unescape(source, i));
                        i += 2;
                    } else if (d == '"') {
                        i++;
                        break;
                    } else {
                        content.append(d);
                        i++;
                    }
                }
                literals.add(new Literal(start, i, content.toString()));
            } else if (c == '\'') {
                i++;
                while (i < n) {
                    char d = source.charAt(i);
                    if (d == '\\' && i + 1 < n) {
                        i += 2;
                    } else if (d == '\'') {
                        i++;
                        break;
                    } else {
                        i++;
                    }
                }
            } else {
                i++;
            }
        }
        return literals;
    }

    private static char unescape(String source, int backslash) {
        char escaped = source.charAt(backslash + 1);
        switch (escaped) {
            case 'n':
                return '\n';
            case 't':
                return '\t';
            case 'r':
                return '\r';
            default:
                return escaped;
        }
    }

    // ------------------------------------------------------------------
    // Records
    // ------------------------------------------------------------------

    record GateEntry(String reason, String spec, Set<String> expressions) {
    }

    record DebtEntry(String owner, String reason, Map<String, Set<String>> expressions) {
    }

    static final class ScanResult {
        final Path root;
        final List<Path> files;
        final Map<String, Set<String>> findings;

        ScanResult(Path root, List<Path> files, Map<String, Set<String>> findings) {
            this.root = root;
            this.files = files;
            this.findings = findings;
        }
    }

    private static void deleteRecursively(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            List<Path> all = paths.sorted((a, b) -> b.compareTo(a)).collect(Collectors.toList());
            for (Path path : all) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
