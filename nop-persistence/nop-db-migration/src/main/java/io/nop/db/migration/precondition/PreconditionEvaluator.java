package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.core.MigrationModelValidator;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.IPreconditionContainer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;

/**
 * The single recursive evaluator of the precondition tree (D2/D10).
 *
 * <p>Boolean semantics never depend on {@code onFail}: {@code and} requires every
 * child, {@code or} any child, {@code not} negates its only child; the expectation of a
 * leaf is applied by its checker before the result enters the combination. Evaluation
 * does not short-circuit so every deterministic failure is collected.</p>
 *
 * <p>Dispatch is by type token, never by generated class name: containers are the
 * tokens {@code and} / {@code or} / {@code not}; every other token resolves a registered
 * checker and an unregistered token is a typed error, never a skip.</p>
 */
public final class PreconditionEvaluator {

    private final Map<String, IPreconditionChecker> checkers;

    public PreconditionEvaluator(Map<String, IPreconditionChecker> checkers) {
        this.checkers = checkers;
    }

    public PreconditionEvaluationResult evaluate(List<DbPreconditionModel> nodes,
                                                 PreconditionEvaluationContext context) {
        List<PreconditionFailure> failures = new ArrayList<>();
        boolean satisfied = true;
        if (nodes != null) {
            boolean soleTopLevel = nodes.size() == 1;
            for (int i = 0; i < nodes.size(); i++) {
                NodeOutcome outcome = evaluateNode(nodes.get(i), null, context, soleTopLevel && i == 0);
                if (!outcome.satisfied) {
                    satisfied = false;
                    failures.addAll(outcome.failures);
                }
            }
        }
        PreconditionOnFail action = satisfied ? null : mostSevere(failures);
        return new PreconditionEvaluationResult(satisfied, action, failures,
                context == null ? null : context.getVersion());
    }

    /**
     * Model-entry check: every leaf type of the tree must have a registered checker.
     * It runs before the ledger seed row, so an unknown type leaves zero history and
     * zero change rows (D11).
     */
    public void requireRegisteredCheckers(List<DbPreconditionModel> nodes, String version) {
        if (nodes == null) {
            return;
        }
        for (DbPreconditionModel node : nodes) {
            requireRegisteredChecker(node, version);
        }
    }

    private void requireRegisteredChecker(DbPreconditionModel node, String version) {
        if (node == null) {
            throw invalid(version, null, "precondition node is null");
        }
        String type = typeOf(node, version);
        if (isContainerType(type)) {
            List<DbPreconditionModel> children = childrenOf(node, version);
            for (DbPreconditionModel child : children) {
                requireRegisteredChecker(child, version);
            }
            return;
        }
        if (!checkers.containsKey(type)) {
            throw new NopException(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE)
                    .param(ARG_PRECONDITION_TYPE, type)
                    .param(ARG_VERSION, version)
                    .param(ARG_PRECONDITION_ID, node.getId());
        }
    }

    private NodeOutcome evaluateNode(DbPreconditionModel node, PreconditionOnFail inheritedDefault,
                                     PreconditionEvaluationContext context, boolean rootPosition) {
        String version = context == null ? null : context.getVersion();
        if (node == null) {
            throw invalid(version, null, "precondition node is null");
        }
        String type = typeOf(node, version);

        String declaredType = node.getType();
        if (declaredType != null && !declaredType.equals(type)) {
            throw invalid(version, node.getId(), "declared type [" + declaredType
                    + "] does not match the model class type [" + type + "]");
        }

        PreconditionOnFail effective = PreconditionOnFail.effective(node.getOnFail(), inheritedDefault);
        switch (type) {
            case PreconditionTypes.AND:
                return evaluateAnd(node, effective, context, rootPosition);
            case PreconditionTypes.OR:
                return evaluateOr(node, effective, context, rootPosition);
            case PreconditionTypes.NOT:
                return evaluateNot(node, effective, context);
            default:
                return evaluateLeaf(node, type, effective, context);
        }
    }

    private NodeOutcome evaluateAnd(DbPreconditionModel node, PreconditionOnFail effective,
                                    PreconditionEvaluationContext context, boolean rootPosition) {
        List<DbPreconditionModel> children = requireArity(node, context, rootPosition, false);
        List<PreconditionFailure> failures = new ArrayList<>();
        boolean satisfied = true;
        for (DbPreconditionModel child : children) {
            NodeOutcome outcome = evaluateNode(child, effective, context, false);
            if (!outcome.satisfied) {
                satisfied = false;
                failures.addAll(outcome.failures);
            }
        }
        return satisfied ? NodeOutcome.satisfied() : NodeOutcome.unsatisfied(failures);
    }

    private NodeOutcome evaluateOr(DbPreconditionModel node, PreconditionOnFail effective,
                                   PreconditionEvaluationContext context, boolean rootPosition) {
        List<DbPreconditionModel> children = requireArity(node, context, rootPosition, false);
        List<PreconditionFailure> failures = new ArrayList<>();
        boolean satisfied = false;
        for (DbPreconditionModel child : children) {
            NodeOutcome outcome = evaluateNode(child, effective, context, false);
            if (outcome.satisfied) {
                satisfied = true;
            } else {
                failures.addAll(outcome.failures);
            }
        }
        return satisfied ? NodeOutcome.satisfied() : NodeOutcome.unsatisfied(failures);
    }

    private NodeOutcome evaluateNot(DbPreconditionModel node, PreconditionOnFail effective,
                                    PreconditionEvaluationContext context) {
        List<DbPreconditionModel> children = requireArity(node, context, false, true);
        NodeOutcome child = evaluateNode(children.get(0), effective, context, false);
        if (!child.satisfied) {
            // the child already fails, so the negation holds; its failure action is not
            // consulted because the child's failure does not contribute to the root
            return NodeOutcome.satisfied();
        }
        // the not node itself contributes when its child is satisfied
        List<PreconditionFailure> failures = new ArrayList<>();
        failures.add(new PreconditionFailure(node.getId(), PreconditionTypes.NOT, effective,
                "not precondition [" + node.getId() + "] is not satisfied: its child ["
                        + children.get(0).getId() + "] is satisfied"));
        return NodeOutcome.unsatisfied(failures);
    }

    private NodeOutcome evaluateLeaf(DbPreconditionModel node, String type, PreconditionOnFail effective,
                                     PreconditionEvaluationContext context) {
        IPreconditionChecker checker = checkers.get(type);
        if (checker == null) {
            String version = context == null ? null : context.getVersion();
            throw new NopException(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE)
                    .param(ARG_PRECONDITION_TYPE, type)
                    .param(ARG_VERSION, version)
                    .param(ARG_PRECONDITION_ID, node.getId());
        }

        PreconditionCheckResult result = checker.check(node, context);
        if (result == null) {
            throw invalid(context == null ? null : context.getVersion(), node.getId(),
                    "checker [" + type + "] returned null; a checker must return a structured result");
        }
        if (result.isSatisfied()) {
            return NodeOutcome.satisfied();
        }
        String message = result.getMessage() == null
                ? "precondition [" + node.getId() + "] of type [" + type + "] is not satisfied"
                : result.getMessage();
        List<PreconditionFailure> failures = new ArrayList<>();
        failures.add(new PreconditionFailure(node.getId(), type, effective, message));
        return NodeOutcome.unsatisfied(failures);
    }

    /**
     * Arity contract: {@code and} / {@code or} need two children, except the synthesized
     * block-level root (reserved id, sole top-level node) which may carry one; {@code not}
     * needs exactly one; zero children is always a model error.
     */
    private List<DbPreconditionModel> requireArity(DbPreconditionModel node,
                                                   PreconditionEvaluationContext context,
                                                   boolean rootPosition, boolean not) {
        String version = context == null ? null : context.getVersion();
        List<DbPreconditionModel> children = childrenOf(node, version);
        int size = children.size();
        if (not) {
            if (size != 1) {
                throw invalid(version, node.getId(), "not requires exactly one child, got " + size);
            }
            return children;
        }
        if (size == 0) {
            throw invalid(version, node.getId(), PreconditionTypes.typeOf(node) + " requires at least one child");
        }
        boolean synthesizedRoot = rootPosition
                && MigrationModelValidator.ROOT_PRECONDITION_ID.equals(node.getId());
        if (size < 2 && !synthesizedRoot) {
            throw invalid(version, node.getId(), PreconditionTypes.typeOf(node)
                    + " requires at least two children, got " + size);
        }
        return children;
    }

    private List<DbPreconditionModel> childrenOf(DbPreconditionModel node, String version) {
        if (!(node instanceof IPreconditionContainer)) {
            throw invalid(version, node.getId(), "container type ["
                    + PreconditionTypes.typeOf(node) + "] is not an IPreconditionContainer");
        }
        List<DbPreconditionModel> children = ((IPreconditionContainer) node).getPreconditions();
        return children == null ? new ArrayList<>() : children;
    }

    private String typeOf(DbPreconditionModel node, String version) {
        try {
            return PreconditionTypes.typeOf(node);
        } catch (NopException e) {
            if (e.getParam(ARG_VERSION) == null) {
                e.param(ARG_VERSION, version);
            }
            if (e.getParam(ARG_PRECONDITION_ID) == null) {
                e.param(ARG_PRECONDITION_ID, node.getId());
            }
            throw e;
        }
    }

    private static boolean isContainerType(String type) {
        return PreconditionTypes.AND.equals(type) || PreconditionTypes.OR.equals(type)
                || PreconditionTypes.NOT.equals(type);
    }

    /**
     * Severity total order {@code HALT > MARK_RAN > WARN > CONTINUE}; declaration order
     * never influences the action.
     */
    public static PreconditionOnFail mostSevere(List<PreconditionFailure> failures) {
        PreconditionOnFail result = null;
        for (PreconditionFailure failure : failures) {
            PreconditionOnFail candidate = failure.getOnFail();
            if (result == null || candidate.severity() > result.severity()) {
                result = candidate;
            }
        }
        return result == null ? PreconditionOnFail.HALT : result;
    }

    private static NopException invalid(String version, String id, String detail) {
        return new NopException(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID)
                .param(ARG_VERSION, version)
                .param(ARG_PRECONDITION_ID, id)
                .param(ARG_DETAIL, detail);
    }

    private static final class NodeOutcome {
        private final boolean satisfied;
        private final List<PreconditionFailure> failures;

        private NodeOutcome(boolean satisfied, List<PreconditionFailure> failures) {
            this.satisfied = satisfied;
            this.failures = failures;
        }

        private static NodeOutcome satisfied() {
            return new NodeOutcome(true, new ArrayList<>());
        }

        private static NodeOutcome unsatisfied(List<PreconditionFailure> failures) {
            return new NodeOutcome(false, failures);
        }
    }
}
