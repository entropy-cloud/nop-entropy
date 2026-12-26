package io.nop.code.lang.java.analyzer;

import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;

/**
 * 对 CombinedTypeSolver 的全量串行化包装：javaparser 3.28 的求解器与其内部缓存/JavaParser
 * 非线程安全，而本仓索引支持可选并行分析且共享 analyzer 并发调用是既有契约。单锁串行全部解析入口，
 * 文件级 analyze 并发契约不变（TestJavaFileAnalyzerConcurrent）。包私有：仅 JavaFileAnalyzer 构造。
 */
final class SerializedTypeSolver implements TypeSolver {

    private final CombinedTypeSolver delegate;
    private TypeSolver parent;

    SerializedTypeSolver(CombinedTypeSolver delegate) {
        this.delegate = delegate;
    }

    CombinedTypeSolver delegate() {
        return delegate;
    }

    @Override
    public TypeSolver getParent() {
        return parent;
    }

    @Override
    public void setParent(TypeSolver parent) {
        this.parent = parent;
    }

    @Override
    public SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveType(String name) {
        synchronized (delegate) {
            return delegate.tryToSolveType(name);
        }
    }

    @Override
    public SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveTypeInModule(String module, String name) {
        synchronized (delegate) {
            return delegate.tryToSolveTypeInModule(module, name);
        }
    }
}
