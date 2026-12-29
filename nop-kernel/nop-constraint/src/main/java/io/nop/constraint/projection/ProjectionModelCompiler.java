/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.core.ConstraintCompileError;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.model.dsl.ConstraintParamDsl;
import io.nop.constraint.model.dsl.ProjectionDslModel;
import io.nop.constraint.model.dsl.ProjectionFieldDsl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compiles the authoring {@link ProjectionDslModel} into the canonical, immutable
 * {@link ProjectionModel} (roadmap WI9).
 *
 * <p>Validation (fail-fast, structured {@link ProjectionCompileError} codes in the style of
 * {@code ConstraintCompileError}): non-empty source/target types, unique field names, non-empty
 * field names/exprs, unique non-empty param names, and field variable references restricted to
 * declared params (plus {@code $this}). Purity classification reuses the WI6 conservative lowering
 * ({@code ConstraintExprLowerer.lowerValue}): an expression outside the subset stays legal authoring
 * input but marks the field non-pure — the evaluator then fails it explicitly and the proof face
 * answers {@code UNPROVABLE}; the compiler does not reject it.</p>
 */
public final class ProjectionModelCompiler {

    /**
     * Compiles the authoring DTO into the canonical projection plan.
     *
     * @throws ProjectionCompileException when validation fails (first collected error)
     */
    public ProjectionModel compile(ProjectionDslModel dsl) {
        if (dsl == null)
            throw new IllegalArgumentException("ProjectionDslModel must not be null");
        List<ConstraintCompileError> errors = new ArrayList<>();

        if (isEmpty(dsl.getSourceType()) || isEmpty(dsl.getTargetType())) {
            errors.add(error(ProjectionCompileError.MODEL_TYPE_MISSING,
                    "projection model requires non-empty sourceType and targetType",
                    dsl.getLocation(), null));
            throw new ProjectionCompileException(errors.get(0), errors);
        }

        Map<String, Object> params = collectParams(dsl, errors);
        Set<String> paramNames = collectParamNames(dsl);
        List<ProjectionField> fields = collectFields(dsl, paramNames, errors);

        if (!errors.isEmpty())
            throw new ProjectionCompileException(errors.get(0), errors);

        return ProjectionModel.of(dsl.getSourceType(), dsl.getTargetType(), params, fields,
                locToSource(dsl.getLocation()));
    }

    private Map<String, Object> collectParams(ProjectionDslModel dsl, List<ConstraintCompileError> errors) {
        Map<String, Object> params = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        if (dsl.getParams() == null)
            return params;
        for (ConstraintParamDsl param : dsl.getParams()) {
            if (param == null)
                continue;
            if (isEmpty(param.getName())) {
                errors.add(error(ProjectionCompileError.PARAM_NAME_MISSING,
                        "projection param requires a non-empty name", dsl.getLocation(), null));
                continue;
            }
            if (!seen.add(param.getName())) {
                errors.add(error(ProjectionCompileError.PARAM_DUPLICATE,
                        "duplicate projection param '" + param.getName() + "'", dsl.getLocation(),
                        param.getName()));
                continue;
            }
            if (param.getDefaultValue() != null)
                params.put(param.getName(), param.getDefaultValue());
        }
        return params;
    }

    private Set<String> collectParamNames(ProjectionDslModel dsl) {
        Set<String> names = new LinkedHashSet<>();
        if (dsl.getParams() == null)
            return names;
        for (ConstraintParamDsl param : dsl.getParams()) {
            if (param != null && !isEmpty(param.getName()))
                names.add(param.getName());
        }
        return names;
    }

    private List<ProjectionField> collectFields(ProjectionDslModel dsl, Set<String> paramNames,
                                                List<ConstraintCompileError> errors) {
        List<ProjectionField> fields = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (dsl.getFields() == null)
            return fields;
        for (ProjectionFieldDsl dslField : dsl.getFields()) {
            if (dslField == null)
                continue;
            if (isEmpty(dslField.getName())) {
                errors.add(error(ProjectionCompileError.FIELD_NAME_MISSING,
                        "projection field requires a non-empty name", dsl.getLocation(), null));
                continue;
            }
            String path = dslField.getName();
            if (!seen.add(dslField.getName())) {
                errors.add(error(ProjectionCompileError.FIELD_DUPLICATE,
                        "duplicate projection field '" + dslField.getName() + "'",
                        dsl.getLocation(), path));
                continue;
            }
            if (isEmpty(dslField.getExpr())) {
                errors.add(error(ProjectionCompileError.FIELD_EXPR_MISSING,
                        "projection field '" + dslField.getName() + "' requires a non-empty expr",
                        dsl.getLocation(), path));
                continue;
            }

            // conservative pure-subset parsing: null outside navigation/arithmetic/literals/params
            ValueExpr expr = ProjectionExprParser.parse(dslField.getExpr(), paramNames);
            boolean pure = expr != null;
            if (pure) {
                String unknown = unknownVar(expr, paramNames);
                if (unknown != null) {
                    errors.add(error(ProjectionCompileError.VAR_UNKNOWN,
                            "projection field '" + dslField.getName()
                                    + "' references unknown variable '" + unknown + "'",
                            dsl.getLocation(), path));
                    continue;
                }
            }
            fields.add(ProjectionField.of(dslField.getName(), dslField.getExpr(),
                    locToSource(dslField.getLocation()), expr, pure));
        }
        return fields;
    }

    /**
     * The first variable reference outside {@code $this} and the declared params; null when the
     * expression only references legal variables.
     */
    private String unknownVar(ValueExpr expr, Set<String> paramNames) {
        if (expr == null)
            return null;
        if (expr instanceof ValueExpr.Var var) {
            String name = var.name();
            if ("$this".equals(name) || "$root".equals(name) || paramNames.contains(name))
                return null;
            return name;
        }
        if (expr instanceof ValueExpr.Nav nav) {
            String unknown = unknownVar(nav.target(), paramNames);
            if (unknown != null)
                return unknown;
            PathSegment segment = nav.segment();
            if (segment instanceof PathSegment.Index index)
                return unknownVar(index.index(), paramNames);
            if (segment instanceof PathSegment.Key key)
                return unknownVar(key.key(), paramNames);
            return null;
        }
        if (expr instanceof ValueExpr.Arith arith) {
            String unknown = unknownVar(arith.left(), paramNames);
            return unknown != null ? unknown : unknownVar(arith.right(), paramNames);
        }
        return null;
    }

    private boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    private ConstraintCompileError error(String code, String message, io.nop.api.core.util.SourceLocation loc,
                                        String path) {
        return new ConstraintCompileError(code, message, locToSource(loc), path);
    }

    private SourceRef locToSource(io.nop.api.core.util.SourceLocation loc) {
        if (loc == null)
            return SourceRef.NONE;
        return SourceRef.of(loc.getPath(), loc.getLine(), loc.getCol());
    }
}
