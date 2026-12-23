/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.api.IBeforeImageContentAccess;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE;

/**
 * The single inverse resolution of a migration (plan D1/D2/D9/D12).
 *
 * <p>It is a <b>view of the handler table</b>, not a second dispatch table: every inverse is
 * obtained from the handler of its forward type
 * ({@link IMigrationChangeHandler#getInverseGenerator()}), so there is no parallel
 * type-to-inverse map that could drift.</p>
 *
 * <p>Sources, in order:</p>
 * <ol>
 *   <li>{@code rollback/impossible=true}: always rejected, even with an explicit block
 *       (lead 2026-12-23).</li>
 *   <li>An explicit {@code <rollback>} changeset: used <b>as a whole</b>, paired by position
 *       ({@code rollback[j]} with forward position {@code j}). A count mismatch is a typed
 *       rejection, never a warning, and nothing is executed. The only exception is an
 *       imported v1 history row without forward change rows: then only an explicit block is
 *       possible.</li>
 *   <li>Otherwise the inverse registry generates one inverse per forward position.</li>
 * </ol>
 *
 * <p>Explicit and generated inverses are never mixed at different positions. A handler-level
 * {@code IMPOSSIBLE} has no automatic inverse; an explicit block is then the only source and
 * it needs {@code allow-destructive-rollback}.</p>
 */
public final class InverseChangeResolver {

    private final MigrationHandlerRegistry handlers;

    public InverseChangeResolver(MigrationHandlerRegistry handlers) {
        this.handlers = Objects.requireNonNull(handlers, "handlers");
    }

    /**
     * Resolves the inverses of the first {@code forwardRowCount} positions of a migration
     * changeset (the whole changeset for a rollback command, the successful prefix for a
     * compensation).
     */
    public InverseResolution resolve(DbMigrationModel migration, List<DbChangeModel> forwardChanges,
                                     int forwardRowCount, InverseResolutionContext context) {
        return doResolve(migration, forwardChanges == null ? Collections.emptyList() : forwardChanges,
                forwardRowCount, context, false);
    }

    /**
     * Resolves the rollback of an imported v1 history row: it has no forward change rows, so
     * only an explicit {@code <rollback>} changeset is allowed (design 04 §7.7).
     */
    public InverseResolution resolveImported(DbMigrationModel migration, InverseResolutionContext context) {
        return doResolve(migration, Collections.emptyList(), 0, context, true);
    }

    private InverseResolution doResolve(DbMigrationModel migration, List<DbChangeModel> forwardChanges,
                                       int forwardRowCount, InverseResolutionContext context,
                                       boolean imported) {
        String version = migration.getVersion();
        ResolutionState state = new ResolutionState();

        RollbackDefinition rollback = migration.getRollback();
        if (rollback != null && Boolean.TRUE.equals(rollback.isImpossible())) {
            state.add(CompensabilityReason.ROLLBACK_IMPOSSIBLE_DECLARED, null,
                    "the migration marks rollback/impossible=true: it is never rolled back, "
                            + "not even with allow-destructive-rollback");
            return state.result(InverseResolution.Source.NONE);
        }

        List<DbChangeModel> explicit = rollback == null ? null : rollback.getChanges();
        if (explicit != null) {
            if (!imported && explicit.size() != forwardChanges.size()) {
                state.add(CompensabilityReason.PAIRING_COUNT_MISMATCH, null,
                        "the explicit rollback changeset has " + explicit.size()
                                + " change(s) but the forward changeset has " + forwardChanges.size()
                                + ": the positions can not be paired one to one");
                return state.result(InverseResolution.Source.EXPLICIT);
            }
            if (explicit.isEmpty() && (imported || forwardRowCount > 0)) {
                state.add(CompensabilityReason.INVERSE_SOURCE_MISSING, null,
                        "the explicit rollback changeset is empty: there is no inverse operation");
                return state.result(InverseResolution.Source.EXPLICIT);
            }
            int count = imported ? explicit.size() : forwardRowCount;
            if (!imported && forwardRowCount > forwardChanges.size()) {
                state.add(CompensabilityReason.PAIRING_POSITION_MISSING, null,
                        "the ledger has " + forwardRowCount + " forward row(s) but the model has only "
                                + forwardChanges.size() + " change(s)");
                return state.result(InverseResolution.Source.EXPLICIT);
            }
            for (int j = 0; j < count; j++) {
                if (context.isSkipped(j)) {
                    // the forward effect was already present (ALREADY_SATISFIED) or was already
                    // compensated: the position is consumed and has no inverse to execute
                    continue;
                }
                DbChangeModel forward = j < forwardChanges.size() ? forwardChanges.get(j) : null;
                BeforeImage image = forward == null ? null
                        : lookupBeforeImage(version, context, forward, declarationsOf(forward));
                addPair(count - 1 - j, j, forward, explicit.get(j), false, image, version, context, state);
            }
            return state.result(InverseResolution.Source.EXPLICIT);
        }

        if (imported) {
            state.add(CompensabilityReason.INVERSE_SOURCE_MISSING, null,
                    "an imported history row has no forward change rows: only an explicit "
                            + "<rollback> changeset can be rolled back");
            return state.result(InverseResolution.Source.NONE);
        }
        if (forwardRowCount > forwardChanges.size()) {
            state.add(CompensabilityReason.PAIRING_POSITION_MISSING, null,
                    "the ledger has " + forwardRowCount + " forward row(s) but the model has only "
                            + forwardChanges.size() + " change(s)");
            return state.result(InverseResolution.Source.GENERATED);
        }

        for (int j = 0; j < forwardRowCount; j++) {
            if (context.isSkipped(j)) {
                // no inverse for a position that was already satisfied or compensated
                continue;
            }
            DbChangeModel forward = forwardChanges.get(j);
            if (forward == null) {
                state.add(CompensabilityReason.PAIRING_POSITION_MISSING, null,
                        "the forward change at position " + j + " is null");
                continue;
            }
            String forwardId = forward.getId();
            if (StringHelper.isBlank(forwardId)) {
                state.add(CompensabilityReason.PAIRING_POSITION_MISSING, null,
                        "the forward change at position " + j + " has no change id");
                continue;
            }
            IMigrationChangeHandler handler = handlers.get(forward.getType());
            if (handler == null) {
                state.add(CompensabilityReason.HANDLER_NOT_REGISTERED, forwardId,
                        "no handler is registered for change type [" + forward.getType() + "]");
                continue;
            }
            ChangeDeclarations declarations = handler.getDeclarations();
            IInverseChangeGenerator generator = handler.getInverseGenerator();
            if (generator == null) {
                if (declarations.hasInverse()) {
                    state.add(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE, forwardId,
                            "the handler declares inverse change type ["
                                    + declarations.getInverseChangeType()
                                    + "] but provides no inverse generator");
                } else {
                    state.add(CompensabilityReason.INVERSE_SOURCE_MISSING, forwardId,
                            "there is neither an explicit <rollback> entry at the paired position "
                                    + "nor a declared inverse change type");
                }
                continue;
            }
            BeforeImage image = lookupBeforeImage(version, context, forward, declarations);
            DbChangeModel inverse = generate(version, j, forward, declarations, image, context, state);
            if (inverse != null) {
                addPair(forwardRowCount - 1 - j, j, forward, inverse, true, image, version, context, state);
            }
        }
        return state.result(InverseResolution.Source.GENERATED);
    }

    private DbChangeModel generate(String version, int j, DbChangeModel forward,
                                   ChangeDeclarations declarations, BeforeImage image,
                                   InverseResolutionContext context, ResolutionState state) {
        IBeforeImageContentAccess contentAccess = context.getBeforeImageProvider()
                instanceof IBeforeImageContentAccess
                ? (IBeforeImageContentAccess) context.getBeforeImageProvider() : null;
        InverseChangeContext generation = new InverseChangeContext(forward, version, j,
                context.getApplyAttempt(), image, context.getOrmModel(), contentAccess);
        DbChangeModel inverse;
        try {
            inverse = handlers.get(forward.getType()).getInverseGenerator().generate(generation);
        } catch (NopException rejection) {
            if (ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE.getErrorCode()
                    .equals(rejection.getErrorCode())) {
                state.add(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE, forward.getId(),
                        "the inverse generator rejected the position: " + rejection.getMessage());
                return null;
            }
            throw rejection;
        }
        if (inverse == null) {
            state.add(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE, forward.getId(),
                    "the inverse generator returned null instead of a change model");
            return null;
        }
        String producedType = inverse instanceof io.nop.db.migration.core.InverseDataChange
                ? ((io.nop.db.migration.core.InverseDataChange) inverse).getDeclaredInverseType()
                : inverse.getType();
        if (declarations.hasInverse()
                && !declarations.getInverseChangeType().equals(producedType)) {
            state.add(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE, forward.getId(),
                    "the inverse generator produced type [" + producedType
                            + "] but the handler declares [" + declarations.getInverseChangeType() + "]");
            return null;
        }
        return inverse;
    }

    private void addPair(int position, int j, DbChangeModel forward, DbChangeModel inverse, boolean generated,
                         BeforeImage image, String version, InverseResolutionContext context,
                         ResolutionState state) {
        String forwardId = forward == null ? null : forward.getId();
        if (inverse == null) {
            state.add(CompensabilityReason.PAIRING_POSITION_MISSING, forwardId,
                    "the inverse at position " + j + " is null");
            return;
        }
        if (StringHelper.isBlank(inverse.getId())) {
            state.add(CompensabilityReason.PAIRING_POSITION_MISSING, forwardId,
                    "the inverse at position " + j + " has no change id");
            return;
        }
        if (handlers.get(inverse.getType()) == null) {
            state.add(CompensabilityReason.PAIRING_POSITION_MISSING, forwardId,
                    "the inverse change " + inverse.getId() + " of type [" + inverse.getType()
                            + "] is not supported by any handler");
            return;
        }
        if (forward == null) {
            // imported history row: there is no forward declaration to adjudicate
            state.addInverse(position, inverse);
            return;
        }
        IMigrationChangeHandler handler = handlers.get(forward.getType());
        if (handler == null) {
            state.add(CompensabilityReason.HANDLER_NOT_REGISTERED, forwardId,
                    "no handler is registered for change type [" + forward.getType() + "]");
            return;
        }
        state.addInverse(position, inverse);
        adjudicateDestructive(j, forward, handler.getDeclarations(), image, version, context, state);
    }

    /**
     * The single destructive policy of the module (plan D7/D9/D12): it is shared by the
     * compensation decision, the repair entry and the rollback command. {@code EXACT} needs
     * nothing; {@code CONDITIONAL} needs a satisfying before-image or the permission;
     * {@code LOSSY} always needs it; a handler-level {@code IMPOSSIBLE} is only reachable
     * through an explicit inverse and then also needs it.
     */
    private void adjudicateDestructive(int position, DbChangeModel forward, ChangeDeclarations declarations,
                                       BeforeImage image, String version,
                                       InverseResolutionContext context, ResolutionState state) {
        Reversibility reversibility = declarations.getReversibility();
        boolean allowDestructive = context.isAllowDestructive();
        switch (reversibility) {
            case EXACT:
                return;
            case CONDITIONAL: {
                BeforeImageRequirement required = declarations.getBeforeImageRequirement();
                if (image == null && context.getBeforeImageProvider() == null) {
                    if (allowDestructive) {
                        state.markDestructive(position);
                    } else {
                        state.add(CompensabilityReason.BEFORE_IMAGE_REQUIRED, forward.getId(),
                                "the change is CONDITIONAL and needs a captured before-image of kind "
                                        + required + ": no before-image provider is configured and "
                                        + "allow-destructive-rollback is false");
                    }
                    return;
                }
                if (image != null && image.satisfies(required)) {
                    return;
                }
                if (image != null && image.getStatus() == BeforeImage.Status.UNREADABLE) {
                    state.add(CompensabilityReason.BEFORE_IMAGE_UNREADABLE, forward.getId(),
                            "the before-image of kind " + required + " can not be read: "
                                    + image.getReason());
                    return;
                }
                if (allowDestructive) {
                    state.markDestructive(position);
                } else {
                    state.add(CompensabilityReason.BEFORE_IMAGE_REQUIRED, forward.getId(),
                            "the change is CONDITIONAL and the before-image of kind " + required
                                    + " is not available (" + (image == null ? "no image"
                                    : image.getStatus() + (image.getReason() == null ? ""
                                    : ": " + image.getReason()))
                                    + "); a destructive inverse needs allow-destructive-rollback");
                }
                return;
            }
            case LOSSY:
                if (allowDestructive) {
                    state.markDestructive(position);
                } else {
                    state.add(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED, forward.getId(),
                            "the change is LOSSY (the inverse restores structure but not data): "
                                    + "allow-destructive-rollback is required");
                }
                return;
            case IMPOSSIBLE:
            default:
                if (allowDestructive) {
                    state.markDestructive(position);
                } else {
                    state.add(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED, forward.getId(),
                            "the handler declares no provably lossless inverse (IMPOSSIBLE): "
                                    + "the explicit <rollback> is destructive and needs "
                                    + "allow-destructive-rollback");
                }
        }
    }

    private ChangeDeclarations declarationsOf(DbChangeModel change) {
        IMigrationChangeHandler handler = change == null ? null : handlers.get(change.getType());
        return handler == null ? null : handler.getDeclarations();
    }

    private static BeforeImage lookupBeforeImage(String version, InverseResolutionContext context,
                                                 DbChangeModel forward,
                                                 ChangeDeclarations declarations) {
        BeforeImageRequirement required = declarations == null
                ? BeforeImageRequirement.NONE : declarations.getBeforeImageRequirement();
        if (required == null || required == BeforeImageRequirement.NONE) {
            return null;
        }
        IBeforeImageProvider provider = context.getBeforeImageProvider();
        if (provider == null) {
            return null;
        }
        BeforeImage image = provider.lookup(
                new BeforeImageKey(version == null ? "" : version, context.getApplyAttempt(),
                        forward.getId()), required);
        if (image == null) {
            throw new NopException(ERR_DB_MIGRATION_BEFORE_IMAGE_INVALID)
                    .param(ARG_VERSION, version)
                    .param(ARG_CHANGE_ID, forward.getId())
                    .param(ARG_DETAIL, "the before-image provider returned null instead of a "
                            + "CAPTURED / NOT_CAPTURED / UNREADABLE answer");
        }
        return image;
    }

    // ------------------------------------------------------------------
    // identity-only mode (plan D12)
    // ------------------------------------------------------------------

    /**
     * One expected inverse operation without its content: the forward position, the inverse
     * change id and the inverse change type. It is everything the recovery classifier may
     * know about a rollback attempt; before-image content is never read.
     */
    public static final class Identity {
        private final int position;
        private final String changeId;
        private final String changeType;
        private final DbChangeModel model;

        Identity(int position, String changeId, String changeType, DbChangeModel model) {
            this.position = position;
            this.changeId = changeId;
            this.changeType = changeType;
            this.model = model;
        }

        /** The forward position (reverse index {@code k}) this inverse compensates. */
        public int getPosition() {
            return position;
        }

        public String getChangeId() {
            return changeId;
        }

        public String getChangeType() {
            return changeType;
        }

        /**
         * The explicit rollback model when the identity comes from an explicit
         * {@code <rollback>} entry (checksum-comparable); {@code null} for a generated
         * inverse, whose content does not exist in identity-only mode.
         */
        public DbChangeModel getModel() {
            return model;
        }
    }

    /**
     * The identity-only result: expected inverse identities in execution order, or a typed
     * problem string when the inverse set can not be proved without content.
     */
    public static final class IdentityResolution {
        private final List<Identity> identities;
        private final String problem;

        IdentityResolution(List<Identity> identities, String problem) {
            this.identities = Collections.unmodifiableList(new ArrayList<>(identities));
            this.problem = problem;
        }

        public List<Identity> getIdentities() {
            return identities;
        }

        public String getProblem() {
            return problem;
        }

        public boolean hasProblem() {
            return problem != null;
        }
    }

    /**
     * Identity-only mode of the same resolution (plan D12): it returns the deterministic
     * inverse id/type/position of every forward position that needs an inverse, without
     * reading before-image content or generating the inverse model.
     *
     * <p>{@code ALREADY_SATISFIED} forward positions are excluded: they were consumed at
     * apply time and produce no inverse row. An explicit {@code <rollback>} block is still
     * paired by position and keeps the user ids.</p>
     */
    public IdentityResolution resolveIdentity(DbMigrationModel migration,
                                              List<NopDbMigrationChange> forwardRows,
                                              boolean imported) {
        if (migration == null) {
            return new IdentityResolution(Collections.emptyList(), "no migration model is available");
        }
        RollbackDefinition rollback = migration.getRollback();
        if (rollback != null && Boolean.TRUE.equals(rollback.isImpossible())) {
            return new IdentityResolution(Collections.emptyList(),
                    "the migration marks rollback/impossible=true");
        }
        List<NopDbMigrationChange> rows = forwardRows == null
                ? Collections.emptyList() : forwardRows;
        List<DbChangeModel> explicit = rollback == null ? null : rollback.getChanges();
        Map<Integer, Identity> identities = new LinkedHashMap<>();

        if (explicit != null) {
            int size = explicit.size();
            if (!imported && size != rows.size()) {
                return new IdentityResolution(Collections.emptyList(),
                        "the explicit rollback changeset has " + size
                                + " change(s) but the forward changeset has " + rows.size());
            }
            for (int j = 0; j < size; j++) {
                if (!imported && rows.get(j) != null
                        && LedgerStates.ALREADY_SATISFIED.equals(rows.get(j).getState())) {
                    continue;
                }
                DbChangeModel change = explicit.get(j);
                identities.put(size - 1 - j,
                        new Identity(size - 1 - j, change.getId(), change.getType(), change));
            }
            return ordered(identities);
        }

        if (imported) {
            return new IdentityResolution(Collections.emptyList(),
                    "an imported history row has no forward change rows: only an explicit "
                            + "<rollback> changeset can be rolled back");
        }
        if (rows.isEmpty()) {
            return new IdentityResolution(Collections.emptyList(),
                    "the ledger has no forward change rows for the applied attempt");
        }
        int size = rows.size();
        for (int j = 0; j < size; j++) {
            NopDbMigrationChange row = rows.get(j);
            if (LedgerStates.ALREADY_SATISFIED.equals(row.getState())) {
                continue;
            }
            IMigrationChangeHandler handler = handlers.get(row.getChangeType());
            if (handler == null) {
                return new IdentityResolution(Collections.emptyList(),
                        "no handler is registered for change type [" + row.getChangeType()
                                + "] at position " + j);
            }
            ChangeDeclarations declarations = handler.getDeclarations();
            if (!declarations.hasInverse()) {
                return new IdentityResolution(Collections.emptyList(),
                        "the handler of change " + row.getChangeId() + " declares no inverse "
                                + "change type at position " + j);
            }
            String inverseId = InverseChangeContext.generatedChangeId(row.getChangeId());
            identities.put(size - 1 - j, new Identity(size - 1 - j, inverseId,
                    declarations.getInverseChangeType(), null));
        }
        return ordered(identities);
    }

    private static IdentityResolution ordered(Map<Integer, Identity> identities) {
        List<Integer> positions = new ArrayList<>(identities.keySet());
        // execution order: pairing position k ascending
        Collections.sort(positions);
        List<Identity> result = new ArrayList<>(positions.size());
        for (Integer position : positions) {
            result.add(identities.get(position));
        }
        return new IdentityResolution(result, null);
    }

    private static final class ResolutionState {
        final Map<Integer, DbChangeModel> inverses = new LinkedHashMap<>();
        final List<CompensabilityIssue> issues = new ArrayList<>();
        final Set<Integer> destructivePositions = new LinkedHashSet<>();
        boolean destructive;

        void add(CompensabilityReason reason, String changeId, String detail) {
            issues.add(new CompensabilityIssue(reason, changeId, detail));
        }

        void addInverse(int position, DbChangeModel inverse) {
            inverses.put(position, inverse);
        }

        void markDestructive(int position) {
            destructive = true;
            destructivePositions.add(position);
        }

        InverseResolution result(InverseResolution.Source source) {
            if (!issues.isEmpty()) {
                // any issue is a typed rejection: expose no executable inverse at all
                return new InverseResolution(Collections.emptyList(), Collections.emptyList(),
                        source, destructive, issues, destructivePositions);
            }
            // execution order is the reverse of the forward positions: the pairing
            // position k runs from 0 (last forward position) upwards
            List<Integer> positions = new ArrayList<>(inverses.keySet());
            Collections.sort(positions);
            List<DbChangeModel> execution = new ArrayList<>(positions.size());
            for (Integer position : positions) {
                execution.add(inverses.get(position));
            }
            return new InverseResolution(execution, positions, source, destructive, issues,
                    destructivePositions);
        }
    }
}
