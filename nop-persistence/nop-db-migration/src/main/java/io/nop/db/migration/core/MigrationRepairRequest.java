package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * One explicit repair request (design 04 §7.5, plan D1/D2).
 *
 * <p>The request names <b>exactly one</b> action and an explicit target version: there is no
 * default action, no "repair everything" and no "first residue" selection. The action is the
 * token form of {@link RepairOption.Kind}, the single action vocabulary of the module: the
 * request stores the token exactly as the caller gave it ({@code RESUME}, {@code --resume} or
 * {@code resume}) and resolves it against that enum when the engine validates the request. No
 * second action enum or token table exists.</p>
 *
 * <p>The confirmation bits ({@link #isConfirmed()} / {@link #isAllowDestructive()}) are part of
 * the request contract for the sub-actions that require an explicit human confirmation. They
 * default to {@code false} and are never defaulted to true; an action that requires one rejects
 * the request without it.</p>
 */
public final class MigrationRepairRequest {

    private final String version;
    private final List<String> actionTokens;
    private final boolean confirmed;
    private final boolean allowDestructive;

    private MigrationRepairRequest(String version, List<String> actionTokens,
                                   boolean confirmed, boolean allowDestructive) {
        this.version = version;
        this.actionTokens = actionTokens == null
                ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(actionTokens));
        this.confirmed = confirmed;
        this.allowDestructive = allowDestructive;
    }

    /**
     * A request for one typed action. The token is the enum name, so the enum stays the only
     * vocabulary.
     */
    public static MigrationRepairRequest of(RepairOption.Kind action, String version) {
        return of(action == null ? null : Collections.singletonList(action), version);
    }

    /**
     * A request for the given actions. More than one is an error at validation time (the
     * request can express it so the rejection is testable); a null element is an unknown
     * action.
     */
    public static MigrationRepairRequest of(List<RepairOption.Kind> actions, String version) {
        List<String> tokens = new ArrayList<>();
        if (actions != null) {
            for (RepairOption.Kind action : actions) {
                tokens.add(action == null ? null : action.name());
            }
        }
        return new MigrationRepairRequest(version, tokens, false, false);
    }

    /**
     * A request from raw action tokens (the CLI form of a later work item, and the explicit
     * "unknown action" test). The tokens are resolved against {@link RepairOption.Kind}.
     */
    public static MigrationRepairRequest ofTokens(String version, String... actionTokens) {
        return new MigrationRepairRequest(version,
                actionTokens == null ? Collections.emptyList() : Arrays.asList(actionTokens),
                false, false);
    }

    /** The same request with the explicit confirmation bit set. */
    public MigrationRepairRequest withConfirmation() {
        return new MigrationRepairRequest(version, actionTokens, true, allowDestructive);
    }

    /** The same request with the explicit destructive-rollback permission set. */
    public MigrationRepairRequest withAllowDestructive() {
        return new MigrationRepairRequest(version, actionTokens, confirmed, true);
    }

    public String getVersion() {
        return version;
    }

    /** The raw action tokens in the order the caller gave them. */
    public List<String> getActionTokens() {
        return actionTokens;
    }

    public boolean isConfirmed() {
        return confirmed;
    }

    public boolean isAllowDestructive() {
        return allowDestructive;
    }

    /**
     * The token parser: case insensitive, an optional {@code --} prefix and {@code -} vs
     * {@code _} are accepted, but the result must be one of the {@link RepairOption.Kind}
     * names. Returns {@code null} for an unknown token.
     */
    static RepairOption.Kind parseAction(String token) {
        if (token == null) {
            return null;
        }
        String normalized = token.trim();
        if (normalized.startsWith("--")) {
            normalized = normalized.substring(2);
        }
        normalized = normalized.replace('-', '_').toUpperCase(Locale.ROOT);
        for (RepairOption.Kind kind : RepairOption.Kind.values()) {
            if (kind.name().equals(normalized)) {
                return kind;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return "MigrationRepairRequest{version=" + version + ", actions=" + actionTokens
                + ", confirmed=" + confirmed + ", allowDestructive=" + allowDestructive + '}';
    }
}
