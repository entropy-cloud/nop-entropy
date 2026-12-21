package io.nop.code.service.identity;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopCodeSymbolAlias;
import io.nop.code.service.NopCodeErrors;
import io.nop.code.service.identity.SymbolAliasGraph.AliasEdge;
import io.nop.code.service.identity.SymbolAliasGraph.Resolution;
import io.nop.code.service.identity.SymbolAliasGraph.Revival;
import io.nop.dao.api.IDaoProvider;
import io.nop.orm.IOrmSession;
import io.nop.orm.IOrmTemplate;

/**
 * ORM-facing symbol identity registry: alias closure, tombstones, revival and the legacy
 * UUID mapping. Pure decisions live in {@link SymbolAliasGraph}; this class only loads,
 * stores and reports.
 *
 * <p>All queries are index-scoped and paginated to exhaustion: a truncated page would
 * silently drop aliases and turn a conflict into an accepted identity.
 */
public class SymbolIdentityRegistry {
    /** A symbol absent for longer than this is a new entity when its key reappears. */
    public static final int DEFAULT_REVIVAL_WINDOW_DAYS = 30;

    public static final String REASON_MIGRATION = "MIGRATION";

    /** Width of symbolKey/oldKey/newKey in the ORM model; longer keys fail loud, never truncate. */
    public static final int MAX_KEY_LENGTH = 2000;

    public static String checkKeyWidth(String key) {
        if (key != null && key.length() > MAX_KEY_LENGTH)
            throw new NopException(NopCodeErrors.ERR_CODE_SYMBOL_KEY_TOO_LONG)
                    .param(NopCodeErrors.ARG_LENGTH, key.length())
                    .param(NopCodeErrors.ARG_MAX_LENGTH, MAX_KEY_LENGTH);
        return key;
    }

    private final IDaoProvider daoProvider;
    private final IOrmTemplate ormTemplate;
    private int revivalWindowDays = DEFAULT_REVIVAL_WINDOW_DAYS;
    private int pageSize = 1000;

    public SymbolIdentityRegistry(IDaoProvider daoProvider, IOrmTemplate ormTemplate) {
        this.daoProvider = daoProvider;
        this.ormTemplate = ormTemplate;
    }

    public int getRevivalWindowDays() {
        return revivalWindowDays;
    }

    public void setRevivalWindowDays(int revivalWindowDays) {
        if (revivalWindowDays < 0)
            throw new IllegalArgumentException("revivalWindowDays must not be negative");
        this.revivalWindowDays = revivalWindowDays;
    }

    public void setPageSize(int pageSize) {
        if (pageSize <= 0)
            throw new IllegalArgumentException("pageSize must be positive");
        this.pageSize = pageSize;
    }

    public List<NopCodeSymbolAlias> loadAliases(String indexId) {
        List<NopCodeSymbolAlias> result = new ArrayList<>();
        long offset = 0;
        while (true) {
            QueryBean query = new QueryBean();
            query.addFilter(FilterBeans.eq("indexId", indexId));
            query.addOrderField("id", false);
            query.setOffset(offset);
            query.setLimit(pageSize);
            List<NopCodeSymbolAlias> batch = daoProvider.daoFor(NopCodeSymbolAlias.class).findAllByQuery(query);
            if (batch.isEmpty())
                return result;
            result.addAll(batch);
            offset += batch.size();
        }
    }

    /** All symbols of one index, paginated (used by migration and conflict listing). */
    public List<NopCodeSymbol> loadSymbols(String indexId) {
        List<NopCodeSymbol> result = new ArrayList<>();
        long offset = 0;
        while (true) {
            QueryBean query = new QueryBean();
            query.addFilter(FilterBeans.eq("indexId", indexId));
            query.addOrderField("id", false);
            query.setOffset(offset);
            query.setLimit(pageSize);
            List<NopCodeSymbol> batch = daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(query);
            if (batch.isEmpty())
                return result;
            result.addAll(batch);
            offset += batch.size();
        }
    }

    /**
     * Resolve keys through the alias closure. Any conflict (one key to several targets, or a
     * cycle) fails loud: silently picking one target would give the same entity two identities.
     */
    public Map<String, String> resolve(String indexId, Collection<String> keys, long now) {
        List<AliasEdge> edges = new ArrayList<>();
        for (NopCodeSymbolAlias alias : loadAliases(indexId)) {
            edges.add(new AliasEdge(alias.getOldKey(), alias.getNewKey(), alias.getStatus(),
                    alias.getValidTo() == null ? null : alias.getValidTo().getTime()));
        }
        Resolution resolution = SymbolAliasGraph.resolve(edges, keys, now);
        if (resolution.hasConflicts()) {
            List<SymbolAliasGraph.Conflict> conflicts = resolution.conflicts();
            throw new NopException(NopCodeErrors.ERR_CODE_SYMBOL_ALIAS_CONFLICT)
                    .param(NopCodeErrors.ARG_INDEX_ID, indexId)
                    .param(NopCodeErrors.ARG_OLD_KEY, conflicts.get(0).oldKey())
                    .param(NopCodeErrors.ARG_TARGETS, describe(conflicts));
        }
        return resolution.resolved();
    }

    private static String describe(List<SymbolAliasGraph.Conflict> conflicts) {
        StringBuilder sb = new StringBuilder();
        for (SymbolAliasGraph.Conflict conflict : conflicts) {
            if (sb.length() > 0)
                sb.append("; ");
            sb.append(conflict.oldKey()).append("->").append(conflict.targets())
                    .append('(').append(conflict.reason()).append(')');
        }
        return sb.toString();
    }

    /** Old keys with several live targets, for the human adjudication queue. */
    public List<SymbolAliasGraph.Conflict> findConflicts(String indexId, long now) {
        List<AliasEdge> edges = new ArrayList<>();
        for (NopCodeSymbolAlias alias : loadAliases(indexId)) {
            edges.add(new AliasEdge(alias.getOldKey(), alias.getNewKey(), alias.getStatus(),
                    alias.getValidTo() == null ? null : alias.getValidTo().getTime()));
        }
        Set<String> keys = new LinkedHashSet<>();
        for (AliasEdge edge : edges)
            keys.add(edge.oldKey());
        return SymbolAliasGraph.resolve(edges, keys, now).conflicts();
    }

    /** Symbols that share one symbolKey inside the index; the unique constraint must reject them. */
    public List<List<NopCodeSymbol>> findSymbolKeyConflicts(String indexId) {
        Map<String, List<NopCodeSymbol>> byKey = new LinkedHashMap<>();
        for (NopCodeSymbol symbol : loadSymbols(indexId)) {
            if (symbol.getSymbolKey() == null)
                continue;
            byKey.computeIfAbsent(symbol.getSymbolKey(), k -> new ArrayList<>()).add(symbol);
        }
        List<List<NopCodeSymbol>> conflicts = new ArrayList<>();
        for (List<NopCodeSymbol> group : byKey.values())
            if (group.size() > 1)
                conflicts.add(group);
        return conflicts;
    }

    /** Old id -> new id mapping for external consumers; only rows that kept a legacy id. */
    public List<LegacyMapping> exportLegacyMapping(String indexId) {
        List<LegacyMapping> out = new ArrayList<>();
        for (NopCodeSymbol symbol : loadSymbols(indexId)) {
            if (symbol.getLegacyId() == null || symbol.getLegacyId().isEmpty())
                continue;
            out.add(new LegacyMapping(symbol.getLegacyId(), symbol.getId(), symbol.getSymbolKey(),
                    symbol.getQualifiedName(), symbol.getFilePath()));
        }
        return out;
    }

    public record LegacyMapping(String legacyId, String symbolId, String symbolKey,
                                String qualifiedName, String filePath) {
    }

    /** Outcome of one file-transition reconciliation. */
    public record TransitionReport(int matched, int tombstoned, int ambiguous, int revived) {
    }

    /**
     * Old symbols per file, read before the reindex deletes them. The map is the input of
     * {@link #reconcileFileTransitions}.
     */
    public Map<String, List<NopCodeSymbol>> snapshotFileSymbols(String indexId, Collection<String> filePaths) {
        Map<String, List<NopCodeSymbol>> out = new LinkedHashMap<>();
        for (String filePath : filePaths) {
            List<NopCodeSymbol> symbols = new ArrayList<>();
            long offset = 0;
            while (true) {
                QueryBean query = new QueryBean();
                query.addFilter(FilterBeans.eq("indexId", indexId));
                query.addFilter(FilterBeans.eq("filePath", filePath));
                query.addOrderField("id", false);
                query.setOffset(offset);
                query.setLimit(pageSize);
                List<NopCodeSymbol> batch = daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(query);
                if (batch.isEmpty())
                    break;
                symbols.addAll(batch);
                offset += batch.size();
            }
            out.put(filePath, symbols);
        }
        return out;
    }

    /**
     * After new symbols were persisted: forward each old identity to its successor, tombstone
     * the vanished ones (with revival-window resolution) and file every ambiguity as a
     * CONFLICT row for human adjudication.
     */
    public TransitionReport reconcileFileTransitions(IOrmSession session, String indexId,
                                                     Map<String, List<NopCodeSymbol>> oldSymbolsByFile,
                                                     Collection<CodeFileAnalysisResult> newResults, long now) {
        Map<String, List<SymbolIdentityMigration.SymbolView>> newByFile = new LinkedHashMap<>();
        for (CodeFileAnalysisResult result : newResults) {
            List<SymbolIdentityMigration.SymbolView> views = new ArrayList<>();
            for (CodeSymbol symbol : result.getSymbols()) {
                views.add(new SymbolIdentityMigration.SymbolView(symbol.getId(), symbol.getSymbolKey(),
                        symbol.getQualifiedName(), symbol.getName(),
                        symbol.getKind() == null ? null : symbol.getKind().name(),
                        result.getFilePath(), symbol.getSignature(), symbol.getBodyFingerprint()));
            }
            newByFile.put(result.getFilePath(), views);
        }

        int matched = 0;
        int tombstoned = 0;
        int ambiguous = 0;
        int revived = 0;
        for (Map.Entry<String, List<NopCodeSymbol>> entry : oldSymbolsByFile.entrySet()) {
            List<SymbolIdentityMigration.SymbolView> oldViews = new ArrayList<>();
            for (NopCodeSymbol symbol : entry.getValue())
                oldViews.add(SymbolIdentityMigration.viewOf(symbol));
            SymbolIdentityMigration.Plan plan = SymbolIdentityMigration.match(oldViews,
                    newByFile.getOrDefault(entry.getKey(), List.of()));

            for (SymbolIdentityMigration.Match match : plan.matches()) {
                matched++;
                // same key means the identity did not move; a self alias would be a cycle
                if (match.newSymbol().symbolKey() == null
                        || match.oldSymbol().identityKey().equals(match.newSymbol().symbolKey()))
                    continue;
                recordAlias(session, indexId, match.oldSymbol().identityKey(), match.newSymbol().symbolKey(),
                        match.reason(), match.oldSymbol().id(), match.newSymbol().id(),
                        SymbolAliasGraph.STATUS_ACTIVE, now);
            }
            for (SymbolIdentityMigration.Tombstone tombstone : plan.tombstones()) {
                Revival resolution = resolveRevival(session, indexId, tombstone.oldSymbol().identityKey(), now);
                if (SymbolAliasGraph.OUTCOME_NEW.equals(resolution.outcome())) {
                    recordTombstone(session, indexId, tombstone.oldSymbol().identityKey(),
                            tombstone.oldSymbol().id(), "symbol not present after reindex", now);
                    tombstoned++;
                } else {
                    revived++;
                }
            }
            for (SymbolIdentityMigration.Ambiguous conflict : plan.ambiguous()) {
                ambiguous++;
                for (SymbolIdentityMigration.SymbolView candidate : conflict.candidates()) {
                    recordAlias(session, indexId, conflict.oldSymbol().identityKey(), candidate.symbolKey(),
                            REASON_MIGRATION, conflict.oldSymbol().id(), candidate.id(),
                            SymbolAliasGraph.STATUS_CONFLICT, now);
                }
            }
        }
        return new TransitionReport(matched, tombstoned, ambiguous, revived);
    }

    /**
     * Idempotent alias write. The row id is derived from the edge, so replaying a migration
     * updates nothing instead of duplicating history.
     */
    public NopCodeSymbolAlias recordAlias(IOrmSession session, String indexId, String oldKey, String newKey,
                                          String reason, String oldSymbolId, String newSymbolId,
                                          String status, long now) {
        if (oldKey == null || oldKey.isEmpty())
            throw new IllegalArgumentException("oldKey must not be empty");
        checkKeyWidth(oldKey);
        checkKeyWidth(newKey);
        String id = SymbolIds.hashId(indexId,
                "alias|" + oldKey + "|" + (newKey == null ? "" : newKey) + "|" + reason);
        NopCodeSymbolAlias existing = daoProvider.daoFor(NopCodeSymbolAlias.class).getEntityById(id);
        if (existing != null)
            return existing;
        NopCodeSymbolAlias alias = (NopCodeSymbolAlias) ormTemplate.newEntity(NopCodeSymbolAlias.class.getName());
        Timestamp timestamp = new Timestamp(now);
        alias.setId(id);
        alias.setIndexId(indexId);
        alias.setOldKey(oldKey);
        alias.setNewKey(newKey);
        alias.setReason(reason);
        alias.setStatus(status);
        alias.setOldSymbolId(oldSymbolId);
        alias.setNewSymbolId(newSymbolId);
        alias.setCreatedAt(timestamp);
        alias.setValidFrom(timestamp);
        session.save(alias);
        return alias;
    }

    /** Record the pre-migration UUID on the row that inherited its identity (write-once). */
    public void backfillLegacyId(IOrmSession session, String symbolId, String legacyId) {
        if (legacyId == null || legacyId.isEmpty())
            return;
        NopCodeSymbol symbol = daoProvider.daoFor(NopCodeSymbol.class).getEntityById(symbolId);
        if (symbol == null || symbol.getLegacyId() != null)
            return;
        symbol.setLegacyId(legacyId);
        session.saveOrUpdate(symbol);
    }

    /** Tombstone: the symbol is gone, its key and id stay reserved for the revival window. */
    public NopCodeSymbolAlias recordTombstone(IOrmSession session, String indexId, String symbolKey,
                                              String symbolId, String deleteReason, long now) {
        NopCodeSymbolAlias alias = recordAlias(session, indexId, symbolKey, null,
                SymbolAliasGraph.REASON_DELETE, symbolId, null, SymbolAliasGraph.STATUS_ACTIVE, now);
        alias.setDeletedAt(new Timestamp(now));
        alias.setDeleteReason(deleteReason);
        session.saveOrUpdate(alias);
        // the revival lookup runs in the same transaction: make the tombstone visible
        session.flush();
        return alias;
    }

    /**
     * Resolve a reappearing key against its tombstone: revive inside the window, renew with a
     * bumped ordinal outside it. The tombstone is closed either way so the decision is auditable.
     */
    public Revival resolveRevival(IOrmSession session, String indexId, String symbolKey, long now) {
        NopCodeSymbolAlias tombstone = null;
        Set<String> existingKeys = new LinkedHashSet<>();
        for (NopCodeSymbolAlias alias : loadAliases(indexId)) {
            if (alias.getOldKey() != null)
                existingKeys.add(alias.getOldKey());
            if (alias.getNewKey() != null)
                existingKeys.add(alias.getNewKey());
            if (SymbolAliasGraph.REASON_DELETE.equals(alias.getReason())
                    && SymbolAliasGraph.STATUS_ACTIVE.equals(alias.getStatus())
                    && symbolKey.equals(alias.getOldKey())) {
                if (tombstone == null || compare(alias.getDeletedAt(), tombstone.getDeletedAt()) > 0)
                    tombstone = alias;
            }
        }
        if (tombstone == null)
            return new Revival(SymbolAliasGraph.OUTCOME_NEW, symbolKey, null);

        long deletedAt = tombstone.getDeletedAt() == null ? 0L : tombstone.getDeletedAt().getTime();
        Revival revival;
        try {
            revival = SymbolAliasGraph.decideRevival(symbolKey, tombstone.getOldSymbolId(),
                    deletedAt, now, revivalWindowDays, existingKeys);
        } catch (IllegalArgumentException unparseableLegacyKey) {
            // A truncated pre-widening key cannot be re-encoded with a bumped ordinal. The
            // deterministic id of the same key is the tombstone's id, so keep it instead of
            // minting an unparseable variant.
            revival = new Revival(SymbolAliasGraph.OUTCOME_REVIVED, symbolKey, tombstone.getOldSymbolId());
        }
        tombstone.setValidTo(new Timestamp(now));
        tombstone.setStatus(SymbolAliasGraph.STATUS_REVIVED);
        session.saveOrUpdate(tombstone);
        if (SymbolAliasGraph.OUTCOME_REVIVED.equals(revival.outcome())) {
            return revival;
        }
        // outside the window: keep the lineage explicit, the new key gets its own identity
        recordAlias(session, indexId, symbolKey, revival.key(), SymbolAliasGraph.REASON_REVIVE,
                tombstone.getOldSymbolId(), null, SymbolAliasGraph.STATUS_ACTIVE, now);
        return revival;
    }

    private static int compare(Timestamp a, Timestamp b) {
        if (a == null)
            return b == null ? 0 : -1;
        if (b == null)
            return 1;
        return a.compareTo(b);
    }
}
