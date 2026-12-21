package io.nop.refactor.orm;

import io.nop.lint.core.node.LintNode;
import io.nop.lint.core.node.LintTree;
import io.nop.lint.core.node.SourceRange;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SourceFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The ORM declaration index (plan 2658 adjudication 3: a structural face,
 * no ORM semantic model load): per entity className, the declaring orm.xml
 * file, the entity element's start-tag range, and every {@code <column>}
 * {@code name}-attribute value span grouped under its prop name. Content of
 * every indexed file rides along for the view-token scan and the
 * symbol-intact reparse.
 */
final class OrmDeclarationIndex implements SymbolResolverAdapter.DeclarationIndex {

    /**
     * One entity's declaration face.
     */
    static final class OrmEntity {
        final String className;
        final String path;
        final SourceRange entityRange;
        final Map<String, List<SourceRange>> propSpans = new LinkedHashMap<>();

        OrmEntity(String className, String path, SourceRange entityRange) {
            this.className = className;
            this.path = path;
            this.entityRange = entityRange;
        }

        void addProp(String name, SourceRange span) {
            propSpans.computeIfAbsent(name, key -> new ArrayList<>()).add(span);
        }

        boolean hasProp(String name) {
            return propSpans.containsKey(name);
        }

        List<SourceRange> spansOf(String name) {
            return propSpans.get(name);
        }

        List<String> propNames() {
            return new ArrayList<>(propSpans.keySet());
        }
    }

    private final Map<String, OrmEntity> entitiesByClassName = new LinkedHashMap<>();
    private final Map<String, String> contentsByPath = new LinkedHashMap<>();
    private int fileCount;

    @Override
    public int fileCount() {
        return fileCount;
    }

    Map<String, OrmEntity> entities() {
        return entitiesByClassName;
    }

    OrmEntity entity(String className) {
        return entitiesByClassName.get(className);
    }

    String content(String path) {
        return contentsByPath.get(path);
    }

    Map<String, String> contents() {
        return contentsByPath;
    }

    void addContent(String path, String content) {
        contentsByPath.putIfAbsent(path, content);
        fileCount++;
    }

    /**
     * True when the path sits on a generated/build surface: a {@code _gen}
     * path segment, a {@code target} path segment, or an underscore-prefixed
     * file name (the plan 2658 adjudication 5 generated-surface discipline).
     */
    static boolean isGeneratedPath(String path) {
        String normalized = path.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String fileName = lastSlash < 0 ? normalized : normalized.substring(lastSlash + 1);
        if (fileName.startsWith("_")) {
            return true;
        }
        for (String segment : normalized.split("/")) {
            if ("_gen".equals(segment) || "target".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Walks one parsed file, collecting entity declarations (tag
     * {@code entity} with a {@code className} attribute) and every
     * {@code column} element's {@code name}-attribute value span inside the
     * entity subtree.
     */
    void indexFile(SourceFile file, LintTree tree) {
        addContent(file.path(), file.content());
        collectEntities(tree.root(), file);
    }

    private void collectEntities(LintNode node, SourceFile file) {
        if ("entity".equals(node.kind())) {
            String className = node.attrValue("className");
            if (className != null && !className.isBlank()) {
                OrmEntity entity = new OrmEntity(className, file.path(), node.range());
                collectColumns(node, file, entity);
                entitiesByClassName.putIfAbsent(className, entity);
                return; // entities do not nest
            }
        }
        for (LintNode child : node.children()) {
            collectEntities(child, file);
        }
    }

    private void collectColumns(LintNode element, SourceFile file, OrmEntity entity) {
        for (LintNode child : element.children()) {
            if ("column".equals(child.kind())) {
                String name = child.attrValue("name");
                if (name != null && !name.isBlank()) {
                    SourceRange span = OrmXmlAttributeSpans.attributeValueSpan(child, "name");
                    if (span != null) {
                        entity.addProp(name, span);
                    }
                }
            }
            collectColumns(child, file, entity);
        }
    }
}
