/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Kind of a boolean quantifier: {@code ALL}/{@code ANY}/{@code NONE}.
 *
 * <p>Empty domain: {@code ALL([])=true}, {@code ANY([])=false}, {@code NONE([])=true};
 * a missing/null domain is {@code UNKNOWN}, not vacuous true.
 * See {@code ai-dev/design/nop-constraint/02-model-semantics.md} sections 2.3 and 6.2.</p>
 */
public enum QuantifierKind {
    ALL, ANY, NONE
}
