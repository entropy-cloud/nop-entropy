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
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.HandlerKind;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.Reversibility;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ORDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_HANDLER_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DUPLICATE_CHANGE_HANDLER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE;

/**
 * The single dispatch source of change types (D1).
 *
 * <p>Registration is a configuration-time contract: no command may race with
 * it. Duplicate registration fails (never last-wins); tests replace a handler
 * through the explicit {@link #override(IMigrationChangeHandler)} entry. The
 * registry is a concurrent map like the other engine registration surfaces.</p>
 */
public final class MigrationHandlerRegistry {
    private final Map<String, IMigrationChangeHandler> handlers = new ConcurrentHashMap<>();
    /**
     * Internal handlers of before-image driven inverse models. They share this registry's
     * dispatch (one table, one lookup) but are not part of the public change matrix: the
     * migration DSL can never produce their types.
     */
    private final Map<String, IMigrationChangeHandler> internalHandlers = new ConcurrentHashMap<>();
    private final Set<String> transitionalTypes = ConcurrentHashMap.newKeySet();

    /**
     * Registers the first handler of a change type. A second registration of the
     * same type is a typed failure.
     */
    public void register(IMigrationChangeHandler handler) {
        validate(handler);
        String changeType = handler.getChangeType();
        IMigrationChangeHandler previous = handlers.putIfAbsent(changeType, handler);
        if (previous != null) {
            throw new NopException(ERR_DB_MIGRATION_DUPLICATE_CHANGE_HANDLER)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_HANDLER_TYPE, previous.getClass().getName());
        }
        if (handler.getKind() == HandlerKind.TRANSITIONAL) {
            transitionalTypes.add(changeType);
        }
    }

    /**
     * Explicit replacement entry (tests and deliberate reconfiguration). It does
     * not change the default transitional ratchet: the set records the default
     * registration, not later overrides.
     */
    public void override(IMigrationChangeHandler handler) {
        validate(handler);
        handlers.put(handler.getChangeType(), handler);
    }

    /**
     * Registers an internal inverse-operation handler. It is reachable through
     * {@link #get(String)} but excluded from {@link #getChangeTypes()}.
     */
    public void registerInternal(IMigrationChangeHandler handler) {
        validate(handler);
        IMigrationChangeHandler previous = internalHandlers.putIfAbsent(handler.getChangeType(), handler);
        if (previous != null) {
            throw new NopException(ERR_DB_MIGRATION_DUPLICATE_CHANGE_HANDLER)
                    .param(ARG_CHANGE_TYPE, handler.getChangeType())
                    .param(ARG_HANDLER_TYPE, previous.getClass().getName());
        }
    }

    public IMigrationChangeHandler get(String changeType) {
        if (changeType == null) {
            return null;
        }
        IMigrationChangeHandler handler = handlers.get(changeType);
        return handler != null ? handler : internalHandlers.get(changeType);
    }

    /**
     * Resolves the handler of one change, failing loudly for a blank or unknown
     * type. It never returns {@code null}.
     */
    public IMigrationChangeHandler require(String changeType, String version, int changeOrder,
                                           String changeId) {
        if (StringHelper.isBlank(changeType)) {
            throw new NopException(ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_CHANGE_ORDER, changeOrder)
                    .param(ARG_VERSION, version);
        }
        IMigrationChangeHandler handler = get(changeType);
        if (handler == null) {
            throw new NopException(ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_CHANGE_ORDER, changeOrder)
                    .param(ARG_VERSION, version);
        }
        return handler;
    }

    public Set<String> getChangeTypes() {
        return Collections.unmodifiableSet(new TreeSet<>(handlers.keySet()));
    }

    /** The internal inverse-operation types (never part of the public matrix). */
    public Set<String> getInternalChangeTypes() {
        return Collections.unmodifiableSet(new TreeSet<>(internalHandlers.keySet()));
    }

    /**
     * The change types whose default handler is still transitional (the
     * ratchet: it may only shrink).
     */
    public Set<String> getTransitionalTypes() {
        return Collections.unmodifiableSet(new TreeSet<>(transitionalTypes));
    }

    public int size() {
        return handlers.size();
    }

    private static void validate(IMigrationChangeHandler handler) {
        if (handler == null) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, null)
                    .param(ARG_DETAIL, "handler is null");
        }
        String changeType = handler.getChangeType();
        if (StringHelper.isBlank(changeType)) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_DETAIL, "changeType is blank");
        }
        if (handler.getChangeModelClass() == null) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_DETAIL, "changeModelClass is null");
        }
        ChangeDeclarations declarations = handler.getDeclarations();
        if (declarations == null) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_DETAIL, "declarations are null");
        }
        requireDeclared(changeType, "guardKind", declarations.getGuardKind());
        requireDeclared(changeType, "replayClass", declarations.getReplayClass());
        requireDeclared(changeType, "atomicity", declarations.getAtomicity());
        requireDeclared(changeType, "reversibility", declarations.getReversibility());
        requireDeclared(changeType, "beforeImageRequirement", declarations.getBeforeImageRequirement());
        boolean impossible = declarations.getReversibility() == Reversibility.IMPOSSIBLE;
        if (impossible == declarations.hasInverse()) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_DETAIL, impossible
                            ? "an IMPOSSIBLE reversibility must not declare an inverse change type"
                            : "a reversible change must declare its inverse change type");
        }
        // An execution-only probe is not a change type: it has no statement model and never
        // participates in inverse resolution, so it is outside the inverse-generator
        // biconditional (its declarations mirror the shadowed type for the existing pins).
        if (!(handler instanceof IExecutionOnlyProbe)) {
            IInverseChangeGenerator generator = handler.getInverseGenerator();
            if (impossible && generator != null) {
                throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                        .param(ARG_CHANGE_TYPE, changeType)
                        .param(ARG_DETAIL, "an IMPOSSIBLE reversibility must not provide an inverse generator");
            }
            if (!impossible && generator == null) {
                throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                        .param(ARG_CHANGE_TYPE, changeType)
                        .param(ARG_DETAIL, "a reversible change must provide its inverse generator "
                                + "(the inverse type alone is not an implementation)");
            }
        }
    }

    private static void requireDeclared(String changeType, String name, Object value) {
        if (value == null) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_DETAIL, name + " is null (there is no optimistic default)");
        }
    }
}
