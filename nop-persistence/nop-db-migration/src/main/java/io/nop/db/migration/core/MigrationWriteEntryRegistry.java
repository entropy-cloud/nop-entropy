/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerUpgrade;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.precondition.IPreconditionChecker;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The registration list of the writing entries (D8/D17): every public method of
 * {@link MigrationEngine} and {@link MigrationLedgerUpgrade} is explicitly classified as
 * either a <em>command</em> or a <em>non-command</em>.
 *
 * <p>A command writes the ledger or executes DDL, so it must hold the whole-command lock;
 * a non-command is configuration, registration, bean lifecycle, an accessor or a read-only
 * gate and must not acquire the exclusive command lock. The classification is a whitelist
 * with a reason per entry: a new public method without an entry is a contract gap and the
 * reflection coverage test fails. Never classify a new method implicitly - add an explicit
 * entry (and, for a command, the corresponding lock wiring).</p>
 *
 * <p>The list covers the two classes that expose the current writing entries. Future
 * command implementations ({@code repair} / {@code baseline} / ...) join it when they
 * land, with the same command/non-command split.</p>
 */
public final class MigrationWriteEntryRegistry {

    /** Whether an entry holds the whole-command lock or is explicitly excluded from it. */
    public enum Kind {
        /** Writes the ledger or executes DDL: must hold the whole-command lock. */
        COMMAND,
        /** Configuration / registration / lifecycle / accessor / read-only gate: no lock. */
        NON_COMMAND
    }

    /**
     * One registered public method: its owner, signature, classification and the reason
     * of that classification.
     */
    public static final class Entry {
        private final Class<?> owner;
        private final String methodName;
        private final List<Class<?>> parameterTypes;
        private final Kind kind;
        private final String reason;

        private Entry(Class<?> owner, String methodName, List<Class<?>> parameterTypes,
                      Kind kind, String reason) {
            this.owner = owner;
            this.methodName = methodName;
            this.parameterTypes = parameterTypes;
            this.kind = kind;
            this.reason = reason;
        }

        public Class<?> getOwner() {
            return owner;
        }

        public String getMethodName() {
            return methodName;
        }

        public List<Class<?>> getParameterTypes() {
            return parameterTypes;
        }

        public Kind getKind() {
            return kind;
        }

        public String getReason() {
            return reason;
        }

        public boolean isCommand() {
            return kind == Kind.COMMAND;
        }

        /**
         * Whether this entry describes the given method (same owner, name and parameter
         * types; the return type and modifiers are not part of the identity).
         */
        public boolean matches(Method method) {
            return method != null
                    && owner.equals(method.getDeclaringClass())
                    && methodName.equals(method.getName())
                    && Arrays.equals(parameterTypes.toArray(new Class<?>[0]), method.getParameterTypes());
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(owner.getSimpleName()).append('#').append(methodName).append('(');
            for (int i = 0; i < parameterTypes.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(parameterTypes.get(i).getSimpleName());
            }
            return sb.append(") [").append(kind).append("]").toString();
        }
    }

    private static final List<Entry> ENTRIES;

    static {
        List<Entry> entries = new ArrayList<>();

        // MigrationEngine commands
        entries.add(command(MigrationEngine.class, "migrate", new Class<?>[]{MigrationContext.class},
                "whole-command writing entry: bootstraps the ledger, executes DDL and writes apply rows"));
        entries.add(command(MigrationEngine.class, "migrateDryRun", new Class<?>[]{MigrationContext.class},
                "whole-command lock entry (migrate --dry-run, design 04 §8.5): reads the newest ledger "
                        + "and mirrors the execution judgements read-only; it bootstraps nothing and writes "
                        + "no row, but its precision depends on holding the same command lock"));
        entries.add(command(MigrationEngine.class, "baseline",
                new Class<?>[]{String.class, boolean.class, MigrationContext.class},
                "whole-command writing entry: writes one explicit baseline history row (and its seed "
                        + "row when absent) under the command lock; it executes no DDL"));
        entries.add(command(MigrationEngine.class, "rollback",
                new Class<?>[]{DbMigrationModel.class, MigrationContext.class},
                "whole-command writing entry: executes inverse DDL and writes rollback rows"));
        entries.add(command(MigrationEngine.class, "repair",
                new Class<?>[]{MigrationRepairRequest.class, MigrationContext.class},
                "whole-command writing entry: scans the residue, executes one explicit repair action "
                        + "and writes its ledger rows"));
        entries.add(command(MigrationEngine.class, "rollback",
                new Class<?>[]{String.class, MigrationContext.class},
                "whole-command writing entry: version-addressed rollback of the latest applied version; "
                        + "the latest check, the model resolution and the rollback share one command lock"));
        entries.add(command(MigrationEngine.class, "rollback",
                new Class<?>[]{RollbackSelection.class, MigrationContext.class},
                "whole-command writing entry: multi-version rollback; the selection, the state gate, "
                        + "the per-version precheck and the ROLLBACK attempts share one command lock"));
        entries.add(command(MigrationEngine.class, "upgradeLedger",
                new Class<?>[]{LedgerUpgradeOptions.class, MigrationContext.class},
                "whole-command writing entry: upgrades the ledger; it holds the engine-resolved command "
                        + "lock across every stage (no outer lock of the facade)"));

        // MigrationEngine non-commands
        entries.add(nonCommand(MigrationEngine.class, "setResourceLockManager",
                new Class<?>[]{IResourceLockManager.class},
                "configuration setter: selects the optional lock manager before any command runs"));
        entries.add(nonCommand(MigrationEngine.class, "setLockProvider", new Class<?>[]{String.class},
                "configuration setter: sets the lock-provider value resolved once at engine initialization"));
        entries.add(nonCommand(MigrationEngine.class, "setLockWaitTimeout", new Class<?>[]{String.class},
                "configuration setter: sets the lock acquisition wait time"));
        entries.add(nonCommand(MigrationEngine.class, "setLockLeaseTime", new Class<?>[]{String.class},
                "configuration setter: sets the lock lease time"));
        entries.add(nonCommand(MigrationEngine.class, "registerPreconditionChecker",
                new Class<?>[]{Class.class, IPreconditionChecker.class},
                "compatibility registration during construction/initialization: keys the in-memory "
                        + "checker table by checker.getPreconditionType(), never by the Class argument"));
        entries.add(nonCommand(MigrationEngine.class, "registerPreconditionChecker",
                new Class<?>[]{String.class, IPreconditionChecker.class},
                "canonical registration during construction/initialization: mutates the in-memory "
                        + "checker table only (duplicate type is a typed error)"));
        entries.add(nonCommand(MigrationEngine.class, "registerHandler",
                new Class<?>[]{IMigrationChangeHandler.class},
                "registration during construction/initialization: mutates the in-memory handler table only "
                        + "(documented contract: never concurrent with a command)"));
        entries.add(nonCommand(MigrationEngine.class, "overrideHandler",
                new Class<?>[]{IMigrationChangeHandler.class},
                "explicit replacement in the single handler table (tests / deliberate reconfiguration); "
                        + "no ledger or DDL write"));
        entries.add(nonCommand(MigrationEngine.class, "registerExecutor",
                new Class<?>[]{String.class, IChangeExecutor.class},
                "legacy test probe registration: wraps the executor as an execution-only probe of the "
                        + "single handler table (documented contract: never concurrent with a command)"));
        entries.add(nonCommand(MigrationEngine.class, "init", new Class<?>[]{},
                "bean lifecycle (@PostConstruct): resolves the lock carrier once, writes no ledger and no DDL"));
        entries.add(nonCommand(MigrationEngine.class, "addMigrationEventListener",
                new Class<?>[]{IMigrationEventListener.class},
                "observability SPI registration (plan 2682 WI20 D5): adds an in-memory listener, "
                        + "writes no ledger row and no DDL"));
        entries.add(nonCommand(MigrationEngine.class, "removeMigrationEventListener",
                new Class<?>[]{IMigrationEventListener.class},
                "observability SPI registration (plan 2682 WI20 D5): removes an in-memory listener, "
                        + "writes no ledger row and no DDL"));
        entries.add(nonCommand(MigrationEngine.class, "planRollback",
                new Class<?>[]{RollbackSelection.class, MigrationContext.class},
                "read-only preview (rollback --dry-run, design 04 §8.5): it renders the inverse plan "
                        + "and aggregates findings, but executes no statement and writes no ledger row"));
        entries.add(nonCommand(MigrationEngine.class, "validate",
                new Class<?>[]{MigrationContext.class},
                "read-only diagnostic (validate, design 04 §8.5): it reads the ledger snapshot and "
                        + "runs the problem judgement, but bootstraps nothing and writes no row"));
        entries.add(nonCommand(MigrationEngine.class, "info",
                new Class<?>[]{MigrationContext.class},
                "read-only diagnostic (info, design 04 §7.2/§8.5): it derives the twelve display "
                        + "states from the same ledger snapshot, but bootstraps nothing, takes no "
                        + "whole-command lock and writes no row"));
        entries.add(nonCommand(MigrationEngine.class, "plan",
                new Class<?>[]{MigrationContext.class},
                "read-only plan preview (design 01 §5.2/design 04 §8.5): it reads the "
                        + "resolved×ledger snapshot and renders the declared plan metadata, but "
                        + "bootstraps nothing, takes no whole-command lock, executes no statement "
                        + "and writes no row"));

        // MigrationLedgerUpgrade commands
        entries.add(command(MigrationLedgerUpgrade.class, "upgrade",
                new Class<?>[]{IDialect.class, LedgerUpgradeOptions.class},
                "whole-command writing entry: renames/creates/imports the ledger and advances the marker"));

        // MigrationLedgerUpgrade non-commands
        entries.add(nonCommand(MigrationLedgerUpgrade.class, "getLedgerModel", new Class<?>[]{},
                "accessor: returns the ledger model, performs no write"));
        entries.add(nonCommand(MigrationLedgerUpgrade.class, "getMarkerStore", new Class<?>[]{},
                "accessor: returns the marker store used by the upgrade command, performs no write itself"));
        entries.add(nonCommand(MigrationLedgerUpgrade.class, "checkNoIncompleteUpgrade",
                new Class<?>[]{IJdbcTemplate.class, String.class},
                "read-only gate: called by migrate/rollback inside their command lock, writes nothing"));
        entries.add(nonCommand(MigrationLedgerUpgrade.class, "checkNoIncompleteUpgrade",
                new Class<?>[]{IJdbcTemplate.class, String.class, MigrationLedgerModel.class},
                "read-only gate: model-explicit overload, writes nothing"));

        ENTRIES = Collections.unmodifiableList(entries);
    }

    private MigrationWriteEntryRegistry() {
    }

    private static Entry command(Class<?> owner, String methodName, Class<?>[] parameterTypes, String reason) {
        return new Entry(owner, methodName, List.of(parameterTypes), Kind.COMMAND, reason);
    }

    private static Entry nonCommand(Class<?> owner, String methodName, Class<?>[] parameterTypes, String reason) {
        return new Entry(owner, methodName, List.of(parameterTypes), Kind.NON_COMMAND, reason);
    }

    /**
     * All registered entries, commands and non-commands.
     */
    public static List<Entry> entries() {
        return ENTRIES;
    }

    /**
     * The registered entry of one method, or {@code null} when it is not registered.
     */
    public static Entry find(Method method) {
        for (Entry entry : ENTRIES) {
            if (entry.matches(method)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * The registered entry of one method; an unregistered method is a contract gap and
     * fails here instead of being treated as a non-command.
     */
    public static Entry require(Method method) {
        Entry entry = find(method);
        if (entry == null) {
            throw new IllegalStateException("public method is not registered as a migration write entry: "
                    + method);
        }
        return entry;
    }

    /**
     * Whether the method is a registered command (it must hold the whole-command lock).
     */
    public static boolean isCommand(Method method) {
        Entry entry = find(method);
        return entry != null && entry.isCommand();
    }

    /**
     * The registered entries of one owner class.
     */
    public static List<Entry> entriesOf(Class<?> owner) {
        Objects.requireNonNull(owner, "owner must not be null");
        List<Entry> result = new ArrayList<>();
        for (Entry entry : ENTRIES) {
            if (entry.getOwner().equals(owner)) {
                result.add(entry);
            }
        }
        return result;
    }
}
