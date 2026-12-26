package io.nop.code.core.semantics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link CodeSemanticsEngine} 语义应用结果与审计面。
 *
 * <p>AMBIGUOUS/unresolved 通过返回结果承载（extractor 通道以 LOG.warn 吞异常，
 * 引擎不得依赖异常传递消解结果——plan 37 R2 MIN-2 裁定）。</p>
 */
public final class CodeSemanticsApplicationReport {
    private final List<String> ambiguous = new ArrayList<>();
    private final List<String> unresolved = new ArrayList<>();
    private int propertySymbolsCreated;
    private int propertySymbolsReused;
    private int accessorExcluded;
    private int classesFolded;
    private int membersRedirected;
    private int propEdges;
    private int conflictsResolved;

    public List<String> getAmbiguous() {
        return Collections.unmodifiableList(ambiguous);
    }

    public List<String> getUnresolved() {
        return Collections.unmodifiableList(unresolved);
    }

    void registerAmbiguous(String what) {
        ambiguous.add(what);
    }

    void registerUnresolved(String what) {
        unresolved.add(what);
    }

    void incrementPropertySymbolsCreated() {
        propertySymbolsCreated++;
    }

    void incrementPropertySymbolsReused() {
        propertySymbolsReused++;
    }

    void incrementAccessorExcluded() {
        accessorExcluded++;
    }

    void incrementClassesFolded() {
        classesFolded++;
    }

    void incrementMembersRedirected(int delta) {
        membersRedirected += delta;
    }

    void incrementPropEdges(int delta) {
        propEdges += delta;
    }

    void incrementConflictsResolved() {
        conflictsResolved++;
    }

    public int getPropertySymbolsCreated() {
        return propertySymbolsCreated;
    }

    public int getPropertySymbolsReused() {
        return propertySymbolsReused;
    }

    public int getAccessorExcluded() {
        return accessorExcluded;
    }

    public int getClassesFolded() {
        return classesFolded;
    }

    public int getMembersRedirected() {
        return membersRedirected;
    }

    public int getPropEdges() {
        return propEdges;
    }

    public int getConflictsResolved() {
        return conflictsResolved;
    }
}
