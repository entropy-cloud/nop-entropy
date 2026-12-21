package io.nop.refactor.orm;

import io.nop.lint.core.node.LintTree;
import io.nop.lint.core.node.SourceRange;
import io.nop.lint.core.xml.XmlSourceParser;
import io.nop.refactor.core.symbol.FileRewrite;
import io.nop.refactor.core.symbol.RenameResolution;
import io.nop.refactor.core.symbol.RenameSpan;
import io.nop.refactor.core.symbol.SymbolDeclaration;
import io.nop.refactor.core.symbol.SymbolKind;
import io.nop.refactor.core.symbol.SymbolReference;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The second {@link SymbolResolverAdapter} implementation (roadmap WI-R2,
 * plan 2658): the ORM model face — the rename unit is the prop name (the
 * orm.xml {@code <column name="...">} attribute value) plus the
 * hand-maintained view.xml reference tokens ({@code <col id="prop"/>}
 * attribute values and the {@code prop[...]} fields text token). The column
 * {@code code} (DB physical name) is explicitly out of scope — code renames
 * belong to the WI-R3 migration channel ({@code nop-cli gen-migration}).
 *
 * <p>Parsing rides the nop-lint-core {@link XmlSourceParser} byte-offset
 * facade plus quote-aware attribute-value sub-location over the start-tag
 * raw text — no ORM semantic model is loaded (plan 2658 adjudication 3):
 * the adapter knows only the structural facts "fqn = entity {@code
 * className} attribute value" and "prop = a {@code <column name>} value
 * inside that entity element". Inheritance/relation prop attribution is
 * v1-unresolved: a prop not found inside the target entity element is
 * UNRESOLVED, never guessed through a parent class.</p>
 *
 * <p>View-token propagation is the honest over-coverage of adjudication 5:
 * any same-named token in the indexed non-generated xml files is a hit
 * (v1 has no view→entity binding table); the generated-surface discipline
 * ({@code _gen} / {@code target/} / {@code _}-prefixed files) skips those
 * files with a structured per-file exclusion summary riding the resolution
 * detail.</p>
 */
public final class OrmSymbolResolverAdapter implements SymbolResolverAdapter {

    public OrmSymbolResolverAdapter() {
    }

    @Override
    public DeclarationIndex buildIndex(List<SourceFile> files) {
        Objects.requireNonNull(files, "files must not be null");
        OrmDeclarationIndex index = new OrmDeclarationIndex();
        for (SourceFile file : files) {
            LintTree tree = XmlSourceParser.parse(file.content());
            index.indexFile(file, tree);
        }
        return index;
    }

    @Override
    public Resolution resolveReference(DeclarationIndex index, SymbolTarget target) {
        OrmDeclarationIndex ormIndex = own(index);
        Located located = locate(ormIndex, target);
        if (located.detail != null) {
            return located.entity != null
                    ? new Resolution(true, located.detail, List.of())
                    : Resolution.unresolved(located.detail);
        }
        List<SymbolReference> references = new ArrayList<>();
        references.add(new SymbolReference(located.prop, located.declarationSpan,
                located.entity.path));
        for (TokenHit hit : viewTokens(ormIndex, located.entity, located.prop).hits()) {
            references.add(new SymbolReference(located.prop, hit.range(), hit.path()));
        }
        return Resolution.of(references);
    }

    @Override
    public RenameResolution renameResolution(DeclarationIndex index, SymbolTarget target,
                                             String newName) {
        OrmDeclarationIndex ormIndex = own(index);
        Located located = locate(ormIndex, target);
        if (located.detail != null && located.entity == null) {
            if (located.outOfScope) {
                return RenameResolution.outOfScope(located.detail);
            }
            return RenameResolution.unresolved(located.detail);
        }
        if (located.outOfScope) {
            return RenameResolution.outOfScope(located.detail);
        }
        OrmDeclarationIndex.OrmEntity entity = located.entity;
        String prop = located.prop;
        if (entity.hasProp(newName)) {
            return RenameResolution.conflict("column '" + newName
                    + "' already exists in entity '" + entity.className + "' ("
                    + entity.path + ") — a prop rename into an existing name is refused "
                    + "fail-closed (the CONFLICT gate of plan 2658 adjudication 6)");
        }

        TokenScan viewScan = viewTokens(ormIndex, entity, prop);
        List<TokenHit> viewHits = viewScan.hits();
        if (located.declarationSpan == null) {
            return RenameResolution.unresolved("no column name declaration locates at "
                    + describe(target) + " in entity '" + entity.className + "'");
        }

        // group the rewrite set per file (orm face first, view face after)
        Map<String, List<RenameSpan>> spansByPath = new LinkedHashMap<>();
        for (SourceRange span : entity.spansOf(prop)) {
            spansByPath.computeIfAbsent(entity.path, key -> new ArrayList<>())
                    .add(new RenameSpan(span, newName));
        }
        for (TokenHit hit : viewHits) {
            spansByPath.computeIfAbsent(hit.path(), key -> new ArrayList<>())
                    .add(new RenameSpan(hit.range(), newName));
        }
        List<FileRewrite> rewrites = new ArrayList<>();
        for (Map.Entry<String, List<RenameSpan>> entry : spansByPath.entrySet()) {
            rewrites.add(new FileRewrite(entry.getKey(), entry.getValue()));
        }

        boolean symbolIntact = computeSymbolIntact(ormIndex, entity, prop, newName,
                spansByPath);

        String detail = "orm face: " + entity.spansOf(prop).size() + " name-attr span(s) in "
                + entity.path + "; view face: " + viewHits.size() + " token(s) across "
                + (spansByPath.size() - 1 <= 0 ? 0 : spansByPath.size() - 1)
                + " view file(s); " + viewScan.skips().size()
                + " generated/target file(s) skipped: "
                + String.join(", ", viewScan.skips())
                + (viewScan.skips().isEmpty() ? "" : " (generated surface — regenerate "
                + "via build)");
        SymbolDeclaration declaration = new SymbolDeclaration(prop,
                located.declarationSpan, SymbolKind.FIELD, entity.path,
                entity.className + "." + prop);
        return RenameResolution.resolvedMultiFile(declaration, rewrites, symbolIntact, detail);
    }

    // --- internal shape ---

    private OrmDeclarationIndex own(DeclarationIndex index) {
        if (!(index instanceof OrmDeclarationIndex ormIndex)) {
            throw new io.nop.refactor.core.NopRefactorException(
                    "the index was not built by this adapter (an adapter consumes only "
                            + "its own index; fail-closed)");
        }
        return ormIndex;
    }

    private static final class Located {
        OrmDeclarationIndex.OrmEntity entity;
        String prop;
        SourceRange declarationSpan;
        String detail;
        boolean outOfScope;
    }

    /**
     * The two locator forms of plan 2658 adjudication 4: an fqn splits at the
     * last dot (entity fqn = the {@code className} attribute value, prop =
     * the tail segment); an offset locates the enclosing column name value or
     * entity start tag.
     */
    private Located locate(OrmDeclarationIndex index, SymbolTarget target) {
        Located located = new Located();
        if (target.isFqnForm()) {
            String fqn = target.fqn();
            int dot = fqn.lastIndexOf('.');
            if (dot <= 0 || dot == fqn.length() - 1) {
                located.detail = "an ORM rename target fqn is '<entity-fqn>.<prop>' "
                        + "(split at the last dot); got '" + fqn + "'";
                return located;
            }
            String entityName = fqn.substring(0, dot);
            located.prop = fqn.substring(dot + 1);
            OrmDeclarationIndex.OrmEntity entity = index.entity(entityName);
            if (entity == null) {
                located.detail = "no entity with className '" + entityName
                        + "' in the indexed module — the index contains "
                        + index.entities().size() + " entities: "
                        + String.join(", ", index.entities().keySet());
                return located;
            }
            located.entity = entity;
            if (!entity.hasProp(located.prop)) {
                located.detail = "entity '" + entity.className + "' has no prop '"
                        + located.prop + "' — its props are: "
                        + String.join(", ", entity.propNames())
                        + " (the column code attribute is not a rename target: code "
                        + "renames go through nop-cli gen-migration)";
                located.entity = null;
                located.prop = null;
                return located;
            }
            List<SourceRange> spans = entity.spansOf(located.prop);
            located.declarationSpan = spans.get(0);
            return located;
        }

        // offset form
        String path = target.path();
        int offset = target.byteOffset().intValue();
        for (OrmDeclarationIndex.OrmEntity entity : index.entities().values()) {
            if (!entity.path.equals(path)) {
                continue;
            }
            for (Map.Entry<String, List<SourceRange>> entry : entity.propSpans
                    .entrySet()) {
                for (SourceRange span : entry.getValue()) {
                    if (span.contains(offset)) {
                        located.entity = entity;
                        located.prop = entry.getKey();
                        located.declarationSpan = span;
                        return located;
                    }
                }
            }
            if (entity.entityRange.contains(offset)) {
                located.outOfScope = true;
                located.entity = entity;
                located.detail = "entity rename (the className attribute and its full "
                        + "dependency chain) is out of scope in v1 (plan 2658 adjudication "
                        + "8): the offset falls on the entity element of '"
                        + entity.className + "'";
                return located;
            }
        }
        located.detail = "no column name declaration locates at offset " + offset + " in '"
                + path + "' (an ORM offset target must fall inside a <column name> "
                + "attribute value)";
        return located;
    }

    private record TokenHit(SourceRange range, String path) {
    }

    private record TokenScan(List<TokenHit> hits, List<String> skips) {
    }

    /**
     * The view-token face (adjudication 5): same-prop-name tokens across the
     * indexed files, generated surfaces skipped with a per-file exclusion
     * record. The entity's own orm.xml is excluded from the token scan (its
     * rewrites come from the declaration spans alone).
     */
    private TokenScan viewTokens(OrmDeclarationIndex index,
                                 OrmDeclarationIndex.OrmEntity entity, String prop) {
        List<TokenHit> hits = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        for (Map.Entry<String, String> file : contentsByPath(index).entrySet()) {
            String path = file.getKey();
            if (path.equals(entity.path)) {
                continue;
            }
            if (OrmDeclarationIndex.isGeneratedPath(path)) {
                skips.add(path + " (generated surface — regenerate via build)");
                continue;
            }
            String content = file.getValue();
            for (SourceRange range : OrmXmlAttributeSpans.attributeValueOccurrences(
                    content, 0, "id", prop)) {
                hits.add(new TokenHit(range, path));
            }
            for (SourceRange range : OrmXmlAttributeSpans.textTokenOccurrences(
                    content, 0, prop)) {
                hits.add(new TokenHit(range, path));
            }
        }
        return new TokenScan(hits, skips);
    }

    private Map<String, String> contentsByPath(OrmDeclarationIndex index) {
        return index.contents();
    }

    /**
     * The symbol-intact assertion (plan 2658 adjudication 9): every rewrite
     * file's post-rename content re-parses; the orm face completes exactly
     * the old→new prop-set swap on the target entity; each view file's new
     * token count equals its planned span count.
     */
    private boolean computeSymbolIntact(OrmDeclarationIndex index,
                                        OrmDeclarationIndex.OrmEntity entity, String prop,
                                        String newName,
                                        Map<String, List<RenameSpan>> spansByPath) {
        for (Map.Entry<String, List<RenameSpan>> entry : spansByPath.entrySet()) {
            String path = entry.getKey();
            String oldContent = index.content(path);
            if (oldContent == null) {
                return false;
            }
            List<SourceRange> ranges = new ArrayList<>();
            for (RenameSpan span : entry.getValue()) {
                ranges.add(span.range());
            }
            String newContent;
            try {
                newContent = OrmXmlAttributeSpans.applySpans(oldContent, ranges, newName);
                OrmXmlAttributeSpans.reparse(newContent);
            } catch (Exception e) {
                return false;
            }
            if (path.equals(entity.path)) {
                OrmDeclarationIndex.OrmEntity renamed = reindexEntity(newContent,
                        entity.className);
                if (renamed == null || !renamed.hasProp(newName) || renamed.hasProp(prop)) {
                    return false;
                }
            } else {
                int newCount = OrmXmlAttributeSpans.attributeValueOccurrences(
                        newContent, 0, "id", newName).size()
                        + OrmXmlAttributeSpans.textTokenOccurrences(newContent, 0, newName)
                        .size();
                if (newCount != entry.getValue().size()) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Re-derives one entity's prop set from rewritten content (a structural
     * re-scan, the ORM-face old→new swap check).
     */
    private OrmDeclarationIndex.OrmEntity reindexEntity(String content, String className) {
        OrmDeclarationIndex index = new OrmDeclarationIndex();
        try {
            LintTree tree = XmlSourceParser.parse(content);
            index.indexFile(new SourceFile("(reparse)", content), tree);
        } catch (Exception e) {
            return null;
        }
        return index.entity(className);
    }

    private String describe(SymbolTarget target) {
        return target.isFqnForm() ? "fqn '" + target.fqn() + "'"
                : "offset " + target.byteOffset() + " in '" + target.path() + "'";
    }
}
