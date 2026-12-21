package io.nop.code.service.identity;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.service.identity.SymbolAliasGraph.Revival;
import io.nop.core.lang.json.JsonTool;
import io.nop.orm.IOrmSession;

/**
 * Legacy-UUID to natural-key migration.
 *
 * <p>Sequence: export a snapshot of the index before the rebuild, rebuild (ids become
 * deterministic), then reconcile the snapshot against the new rows. Every old symbol ends
 * in exactly one bucket - matched, tombstoned or ambiguous - and the report asserts that
 * conservation instead of silently merging duplicates.
 */
public final class SymbolIdentityMigration {
    public static final String SNAPSHOT_FORMAT = "nop-code-symbol-snapshot-v1";

    private SymbolIdentityMigration() {
    }

    public record SymbolView(String id, String symbolKey, String qualifiedName, String name,
                             String kind, String filePath, String signature, String bodyFingerprint) {
        /** Legacy rows have no key: the old UUID is the identity to forward. */
        public String identityKey() {
            return symbolKey != null && !symbolKey.isEmpty() ? symbolKey : id;
        }
    }

    public record Match(SymbolView oldSymbol, SymbolView newSymbol, String reason, boolean lowConfidence) {
    }

    public record Tombstone(SymbolView oldSymbol) {
    }

    public record Ambiguous(SymbolView oldSymbol, List<SymbolView> candidates) {
    }

    public record Plan(List<Match> matches, List<Tombstone> tombstones, List<Ambiguous> ambiguous) {
        public boolean isConserved(int snapshotSize) {
            return snapshotSize == matches.size() + tombstones.size() + ambiguous.size();
        }

        public List<Match> confirmed() {
            return matches.stream().filter((match) -> !match.lowConfidence()).toList();
        }

        /** Low-confidence pairings: recorded for a human, never applied automatically. */
        public List<Match> proposals() {
            return matches.stream().filter(Match::lowConfidence).toList();
        }
    }

    public record Snapshot(String format, String indexId, long createdAt, List<SymbolView> symbols) {
    }

    public record Report(String indexId, int snapshotSymbols, int matched, int proposed, int merged,
                         int tombstoned, int ambiguous, boolean conserved, List<Match> matches,
                         List<String> ambiguousOldKeys, List<String> tombstonedOldKeys) {
    }

    public static SymbolView viewOf(NopCodeSymbol symbol) {
        return new SymbolView(symbol.getId(), symbol.getSymbolKey(), symbol.getQualifiedName(),
                symbol.getName(), symbol.getKind(), symbol.getFilePath(), symbol.getSignature(),
                io.nop.code.core.util.ExtDataHelper.getBodyFingerprint(symbol.getExtData()));
    }

    /**
     * Pair old and new symbols without guessing when several candidates fit. Matching order:
     * exact signature, then qualified name, then kind+name - all scoped to the same file.
     */
    public static Plan match(List<SymbolView> oldSymbols, List<SymbolView> newSymbols) {
        Buckets buckets = new Buckets(newSymbols);
        Set<String> claimed = new LinkedHashSet<>();
        List<Match> matches = new ArrayList<>();
        List<Tombstone> tombstones = new ArrayList<>();
        List<Ambiguous> ambiguous = new ArrayList<>();
        for (SymbolView oldSymbol : oldSymbols) {
            List<Bucket> ordered = buckets.ordered(oldSymbol);
            Match found = null;
            List<SymbolView> firstAmbiguous = null;
            for (Bucket bucket : ordered) {
                List<SymbolView> free = bucket.symbols().stream()
                        .filter((candidate) -> !claimed.contains(candidate.id())).toList();
                if (free.size() == 1) {
                    SymbolView newSymbol = free.get(0);
                    claimed.add(newSymbol.id());
                    found = new Match(oldSymbol, newSymbol, reasonFor(oldSymbol, newSymbol), bucket.lowConfidence());
                    break;
                }
                if (free.size() > 1 && firstAmbiguous == null)
                    firstAmbiguous = free;
            }
            if (found != null)
                matches.add(found);
            else if (firstAmbiguous != null)
                ambiguous.add(new Ambiguous(oldSymbol, firstAmbiguous));
            else
                tombstones.add(new Tombstone(oldSymbol));
        }
        return new Plan(matches, tombstones, ambiguous);
    }

    private record Bucket(String key, List<SymbolView> symbols, boolean lowConfidence) {
    }

    /** Indexes by file-scoped and global keys, in descending confidence order. */
    private static final class Buckets {
        private final Map<String, List<SymbolView>> localFingerprint = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> globalFingerprint = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> localSignature = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> globalSignature = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> localQualified = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> globalQualified = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> localNameKind = new LinkedHashMap<>();
        private final Map<String, List<SymbolView>> globalNameKind = new LinkedHashMap<>();

        Buckets(List<SymbolView> newSymbols) {
            for (SymbolView symbol : newSymbols) {
                String file = nullToEmpty(symbol.filePath());
                String nameKind = symbol.kind() + "|" + symbol.name();
                if (symbol.bodyFingerprint() != null) {
                    String fingerprint = symbol.kind() + "|" + symbol.bodyFingerprint();
                    localFingerprint.computeIfAbsent(file + "|" + fingerprint, k -> new ArrayList<>()).add(symbol);
                    globalFingerprint.computeIfAbsent(fingerprint, k -> new ArrayList<>()).add(symbol);
                }
                if (symbol.signature() != null) {
                    String signature = symbol.kind() + "|" + symbol.name() + "|" + symbol.signature();
                    localSignature.computeIfAbsent(file + "|" + signature, k -> new ArrayList<>()).add(symbol);
                    globalSignature.computeIfAbsent(signature, k -> new ArrayList<>()).add(symbol);
                }
                localQualified.computeIfAbsent(file + "|" + symbol.qualifiedName(), k -> new ArrayList<>()).add(symbol);
                globalQualified.computeIfAbsent(symbol.qualifiedName(), k -> new ArrayList<>()).add(symbol);
                localNameKind.computeIfAbsent(file + "|" + nameKind, k -> new ArrayList<>()).add(symbol);
                globalNameKind.computeIfAbsent(nameKind, k -> new ArrayList<>()).add(symbol);
            }
        }

        List<Bucket> ordered(SymbolView oldSymbol) {
            String file = nullToEmpty(oldSymbol.filePath());
            String nameKind = oldSymbol.kind() + "|" + oldSymbol.name();
            List<Bucket> out = new ArrayList<>();
            if (oldSymbol.bodyFingerprint() != null) {
                String fingerprint = oldSymbol.kind() + "|" + oldSymbol.bodyFingerprint();
                add(out, file + "|" + fingerprint, localFingerprint, false);
                add(out, fingerprint, globalFingerprint, false);
            }
            if (oldSymbol.signature() != null) {
                String signature = oldSymbol.kind() + "|" + oldSymbol.name() + "|" + oldSymbol.signature();
                add(out, file + "|" + signature, localSignature, false);
                add(out, signature, globalSignature, false);
            }
            add(out, file + "|" + oldSymbol.qualifiedName(), localQualified, false);
            add(out, oldSymbol.qualifiedName(), globalQualified, false);
            add(out, file + "|" + nameKind, localNameKind, true);
            add(out, nameKind, globalNameKind, true);
            return out;
        }

        private static void add(List<Bucket> out, String key, Map<String, List<SymbolView>> index,
                                boolean lowConfidence) {
            List<SymbolView> symbols = index.get(key);
            if (symbols != null && !symbols.isEmpty())
                out.add(new Bucket(key, symbols, lowConfidence));
        }
    }

    private static String reasonFor(SymbolView oldSymbol, SymbolView newSymbol) {
        if (!nullToEmpty(oldSymbol.filePath()).equals(nullToEmpty(newSymbol.filePath())))
            return SymbolAliasGraph.REASON_MOVE;
        if (!nullToEmpty(oldSymbol.qualifiedName()).equals(nullToEmpty(newSymbol.qualifiedName())))
            return SymbolAliasGraph.REASON_RENAME;
        return SymbolIdentityRegistry.REASON_MIGRATION;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public static Snapshot snapshot(SymbolIdentityRegistry registry, String indexId, long now) {
        List<SymbolView> symbols = new ArrayList<>();
        for (NopCodeSymbol symbol : registry.loadSymbols(indexId))
            symbols.add(viewOf(symbol));
        return new Snapshot(SNAPSHOT_FORMAT, indexId, now, symbols);
    }

    /**
     * Reconcile a pre-rebuild snapshot against the current rows: matched old ids become
     * aliases (and backfill {@code legacyId}), vanished ones become tombstones, and every
     * ambiguous old id is written as an explicit CONFLICT row instead of being merged.
     */
    public static Report reconcile(SymbolIdentityRegistry registry, IOrmSession session, Snapshot snapshot,
                                   long now) {
        if (!SNAPSHOT_FORMAT.equals(snapshot.format()))
            throw new IllegalArgumentException("unsupported snapshot format: " + snapshot.format());
        List<SymbolView> current = new ArrayList<>();
        for (NopCodeSymbol symbol : registry.loadSymbols(snapshot.indexId()))
            current.add(viewOf(symbol));
        Plan plan = match(snapshot.symbols(), current);

        int merged = 0;
        int proposed = 0;
        int tombstoned = 0;
        Set<String> claimedNewIds = new LinkedHashSet<>();
        for (Match match : plan.matches()) claimedNewIds.add(match.newSymbol().id());
        for (Match match : plan.matches()) {
            if (match.newSymbol().symbolKey() == null
                    || match.oldSymbol().identityKey().equals(match.newSymbol().symbolKey()))
                continue;
            if (match.lowConfidence()) {
                // low confidence is a proposal for a human, never an applied identity
                proposed++;
                registry.recordAlias(session, snapshot.indexId(), match.oldSymbol().identityKey(),
                        match.newSymbol().symbolKey(), match.reason(), match.oldSymbol().id(),
                        match.newSymbol().id(), SymbolAliasGraph.STATUS_PENDING, now);
                continue;
            }
            registry.recordAlias(session, snapshot.indexId(), match.oldSymbol().identityKey(),
                    match.newSymbol().symbolKey(), match.reason(), match.oldSymbol().id(),
                    match.newSymbol().id(), SymbolAliasGraph.STATUS_ACTIVE, now);
            registry.backfillLegacyId(session, match.newSymbol().id(), match.oldSymbol().id());
        }
        for (Tombstone tombstone : plan.tombstones()) {
            // merge: the old symbol's declaration still exists under a claimed new symbol
            List<SymbolView> mergedTargets = current.stream()
                    .filter((candidate) -> claimedNewIds.contains(candidate.id())
                            && nullToEmpty(candidate.filePath()).equals(nullToEmpty(tombstone.oldSymbol().filePath()))
                            && java.util.Objects.equals(candidate.kind(), tombstone.oldSymbol().kind())
                            && java.util.Objects.equals(candidate.name(), tombstone.oldSymbol().name()))
                    .toList();
            if (mergedTargets.size() == 1) {
                merged++;
                registry.recordAlias(session, snapshot.indexId(), tombstone.oldSymbol().identityKey(),
                        mergedTargets.get(0).symbolKey(), SymbolAliasGraph.REASON_MERGE,
                        tombstone.oldSymbol().id(), mergedTargets.get(0).id(),
                        SymbolAliasGraph.STATUS_ACTIVE, now);
                continue;
            }
            Revival revival = registry.resolveRevival(session, snapshot.indexId(),
                    tombstone.oldSymbol().identityKey(), now);
            if (SymbolAliasGraph.OUTCOME_NEW.equals(revival.outcome())) {
                registry.recordTombstone(session, snapshot.indexId(), tombstone.oldSymbol().identityKey(),
                        tombstone.oldSymbol().id(), "symbol not present after reindex", now);
                tombstoned++;
            }
        }
        for (Ambiguous entry : plan.ambiguous()) {
            // split: one old identity is claimed by several new declarations; keep every
            // candidate as an explicit conflict until a human rules
            for (SymbolView candidate : entry.candidates()) {
                registry.recordAlias(session, snapshot.indexId(), entry.oldSymbol().identityKey(),
                        candidate.symbolKey(), SymbolAliasGraph.REASON_SPLIT, entry.oldSymbol().id(),
                        candidate.id(), SymbolAliasGraph.STATUS_CONFLICT, now);
            }
        }

        int snapshotSize = snapshot.symbols().size();
        if (!plan.isConserved(snapshotSize))
            throw new IllegalStateException("migration is not conserved: snapshot=" + snapshotSize
                    + " matched=" + plan.matches().size() + " tombstoned=" + plan.tombstones().size()
                    + " ambiguous=" + plan.ambiguous().size());
        return new Report(snapshot.indexId(), snapshotSize, plan.matches().size(), proposed, merged,
                tombstoned, plan.ambiguous().size(), plan.isConserved(snapshotSize), plan.matches(),
                plan.ambiguous().stream().map((entry) -> entry.oldSymbol().identityKey()).toList(),
                plan.tombstones().stream().map((entry) -> entry.oldSymbol().identityKey()).toList());
    }

    public static void writeJson(File file, Object value) throws IOException {
        Files.write(file.toPath(), (JsonTool.stringify(value, null, "  ") + "\n").getBytes(StandardCharsets.UTF_8));
    }

    public static <T> T readJson(File file, Class<T> type) throws IOException {
        return JsonTool.parseBeanFromText(Files.readString(file.toPath(), StandardCharsets.UTF_8), type);
    }

    /**
     * Ops entry point (run with the nop-code application classpath/config):
     *
     * <pre>
     * SymbolIdentityMigration export &lt;indexId&gt; &lt;snapshot.json&gt;
     * SymbolIdentityMigration conflicts &lt;indexId&gt; &lt;conflicts.json&gt;
     * SymbolIdentityMigration reconcile &lt;snapshot.json&gt; &lt;report.json&gt;
     * </pre>
     */
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: SymbolIdentityMigration export <indexId> <snapshot.json>");
            System.err.println("       SymbolIdentityMigration conflicts <indexId> <conflicts.json>");
            System.err.println("       SymbolIdentityMigration reconcile <snapshot.json> <report.json>");
            System.exit(2);
        }
        io.nop.core.initialize.CoreInitialization.initialize();
        try {
            io.nop.dao.api.IDaoProvider daoProvider =
                    io.nop.api.core.ioc.BeanContainer.instance().getBeanByType(io.nop.dao.api.IDaoProvider.class);
            io.nop.orm.IOrmTemplate ormTemplate =
                    io.nop.api.core.ioc.BeanContainer.instance().getBeanByType(io.nop.orm.IOrmTemplate.class);
            SymbolIdentityRegistry registry = new SymbolIdentityRegistry(daoProvider, ormTemplate);
            long now = System.currentTimeMillis();
            if ("export".equals(args[0])) {
                Snapshot snapshot = snapshot(registry, args[1], now);
                writeJson(new File(args[2]), snapshot);
                System.out.println("exported " + snapshot.symbols().size() + " symbol(s) from " + args[1]
                        + " -> " + args[2]);
            } else if ("conflicts".equals(args[0])) {
                java.util.Map<String, Object> report = new java.util.LinkedHashMap<>();
                List<Map<String, Object>> keyConflicts = new ArrayList<>();
                for (List<io.nop.code.dao.entity.NopCodeSymbol> group : registry.findSymbolKeyConflicts(args[1])) {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("symbolKey", group.get(0).getSymbolKey());
                    row.put("ids", group.stream().map(io.nop.code.dao.entity.NopCodeSymbol::getId).toList());
                    row.put("filePaths", group.stream().map(io.nop.code.dao.entity.NopCodeSymbol::getFilePath)
                            .distinct().toList());
                    keyConflicts.add(row);
                }
                report.put("symbolKeyConflicts", keyConflicts);
                report.put("aliasConflicts", registry.findConflicts(args[1], now));
                writeJson(new File(args[2]), report);
                System.out.println("conflicts: " + keyConflicts.size() + " symbolKey group(s), "
                        + registry.findConflicts(args[1], now).size() + " alias group(s) -> " + args[2]);
                if (!keyConflicts.isEmpty())
                    System.exit(1);
            } else if ("reconcile".equals(args[0])) {
                Snapshot snapshot = readJson(new File(args[1]), Snapshot.class);
                Report[] holder = new Report[1];
                ormTemplate.runInSession(session -> {
                    holder[0] = reconcile(registry, session, snapshot, now);
                    return null;
                });
                writeJson(new File(args[2]), holder[0]);
                System.out.println("reconciled " + holder[0].snapshotSymbols() + " symbol(s): "
                        + holder[0].matched() + " matched, " + holder[0].tombstoned() + " tombstoned, "
                        + holder[0].ambiguous() + " ambiguous -> " + args[2]);
            } else {
                System.err.println("unknown command: " + args[0]);
                System.exit(2);
            }
        } finally {
            io.nop.core.initialize.CoreInitialization.destroy();
        }
    }
}
