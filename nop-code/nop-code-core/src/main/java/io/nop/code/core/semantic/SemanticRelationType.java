package io.nop.code.core.semantic;

/**
 * Predefined semantic edge relation types.
 */
public enum SemanticRelationType {
    SEMANTICALLY_SIMILAR_TO,
    CONCEPTUALLY_RELATED_TO,
    SOLVES_SAME_PROBLEM,
    IMPLEMENTS_PATTERN,
    ALTERNATIVE_OF,
    DOCUMENTED_BY,
    RATIONALE_FOR,
    CROSS_LANGUAGE_PEER,
    // N10.1（plan 37）：stringPropPath 规则产出的属性引用边
    // （字符串字面量上下文 → PROPERTY 符号，INFERRED/FRAMEWORK_INFERENCE）
    REFERENCES_PROPERTY
}
