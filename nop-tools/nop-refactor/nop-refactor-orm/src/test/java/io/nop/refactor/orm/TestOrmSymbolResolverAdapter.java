package io.nop.refactor.orm;

import io.nop.lint.core.node.SourceRange;
import io.nop.refactor.core.symbol.FileRewrite;
import io.nop.refactor.core.symbol.RenameResolution;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SourceFile;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SymbolTarget;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ORM adapter's unit matrix (plan 2658 Phase 1): declaration indexing
 * over XmlSourceParser byte offsets, fqn/offset double location, the
 * four-state rename face, the generated-surface skip discipline, and the
 * post-rename symbol-intact assertion — all structural, no ORM semantic
 * model load.
 */
public class TestOrmSymbolResolverAdapter {

    static final String ORM = """
            <?xml version="1.0" encoding="UTF-8"?>
            <orm>
                <entity className="app.demo.dao.entity.ErpDemoEmployee" displayName="员工">
                    <column name="birthDate" displayName="出生日期" code="BIRTH_DATE" stdSqlType="DATE" propId="7"/>
                    <column name="paymentDate" displayName="发放日期" code="PAYMENT_DATE" stdSqlType="DATE" propId="8"/>
                    <index name="IDX_erp_demo_employee_payment_date">
                        <column name="paymentDate"/>
                    </index>
                </entity>
                <entity className="app.demo.dao.entity.ErpDemoDept" displayName="部门">
                    <column name="deptName" displayName="部门名" code="DEPT_NAME" propId="1"/>
                </entity>
            </orm>
            """;

    static final String VIEW = """
            <?xml version="1.0" encoding="UTF-8"?>
            <view>
                <grid>
                    <col id="birthDate" width="120"/>
                    <col id="paymentDate" width="120"/>
                </grid>
                <form>
                    <fields>
                        birthDate[出生日期] paymentDate[发放日期]
                    </fields>
                </form>
            </view>
            """;

    static final String GEN_VIEW = """
            <?xml version="1.0" encoding="UTF-8"?>
            <view>
                <grid><col id="paymentDate"/></grid>
            </view>
            """;

    private static SymbolResolverAdapter adapter() {
        return new OrmSymbolResolverAdapter();
    }

    private static SymbolResolverAdapter.DeclarationIndex index() {
        return adapter().buildIndex(List.of(
                new SourceFile("/m/app.demo.orm.xml", ORM),
                new SourceFile("/m/pages/ErpDemo.view.xml", VIEW),
                new SourceFile("/m/_gen/_ErpDemo.view.xml", GEN_VIEW),
                new SourceFile("/m/target/classes/_vfs/ErpDemo.view.xml", GEN_VIEW)));
    }

    @Test
    public void languageIdDerivesToOrm() {
        assertEquals("orm", adapter().languageId());
    }

    @Test
    public void serviceLoaderDiscoversTheOrmAdapter() {
        List<SymbolResolverAdapter> found = new java.util.ArrayList<>();
        for (SymbolResolverAdapter a : java.util.ServiceLoader.load(SymbolResolverAdapter.class,
                OrmSymbolResolverAdapter.class.getClassLoader())) {
            found.add(a);
        }
        assertTrue(found.stream().anyMatch(a -> a instanceof OrmSymbolResolverAdapter),
                "the META-INF/services registration is on the classpath");
    }

    @Test
    public void foreignIndexIsRejectedFailClosed() {
        SymbolResolverAdapter.DeclarationIndex foreign = new SymbolResolverAdapter.DeclarationIndex() {
            @Override
            public int fileCount() {
                return 0;
            }
        };
        assertThrows(io.nop.refactor.core.NopRefactorException.class,
                () -> adapter().resolveReference(foreign, SymbolTarget.ofFqn("a.B.x")));
    }

    @Test
    public void fqnFormResolvesWithOrmAndViewSpans() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofFqn("app.demo.dao.entity.ErpDemoEmployee.paymentDate"),
                "payDate");
        assertEquals(RenameResolution.State.RESOLVED, r.state(), r.detail());
        assertTrue(r.symbolIntact(), r.detail());
        List<FileRewrite> rewrites = r.fileRewrites();
        assertEquals(2, rewrites.size(), r.detail());
        FileRewrite ormRewrite = rewriteOf(rewrites, "/m/app.demo.orm.xml");
        assertEquals(2, ormRewrite.spans().size(),
                "both column name attrs (element + index) rename: " + r.detail());
        FileRewrite viewRewrite = rewriteOf(rewrites, "/m/pages/ErpDemo.view.xml");
        assertEquals(2, viewRewrite.spans().size(),
                "col id attr + the fields text token: " + r.detail());
        assertTrue(r.detail().contains("target/classes/_vfs/ErpDemo.view.xml"),
                "the generated skip list rides the detail: " + r.detail());
        assertTrue(r.detail().contains("_gen"), r.detail());
        // spans land exactly on the attribute value bytes
        SourceRange span = ormRewrite.spans().get(0).range();
        assertEquals("paymentDate", slice(ORM, span), "the span slices the name value");
    }

    @Test
    public void offsetFormResolvesInsideColumnNameValue() {
        int offset = byteIndexOf(ORM, "name=\"paymentDate\" displayName");
        int inside = offset + "name=\"".getBytes(UTF8).length + 3;
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofOffset("/m/app.demo.orm.xml", inside), "payDate");
        assertEquals(RenameResolution.State.RESOLVED, r.state(), r.detail());
        assertTrue(r.symbolIntact(), r.detail());
    }

    @Test
    public void offsetOnEntityTagIsOutOfScope() {
        int offset = byteIndexOf(ORM, "<entity className=");
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofOffset("/m/app.demo.orm.xml", offset + 2), "X");
        assertEquals(RenameResolution.State.OUT_OF_SCOPE, r.state(), r.detail());
        assertTrue(r.detail().contains("out of scope"), r.detail());
    }

    @Test
    public void offsetOnNonDeclarationIsUnresolved() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofOffset("/m/app.demo.orm.xml", 0), "X");
        assertEquals(RenameResolution.State.UNRESOLVED, r.state(), r.detail());
    }

    @Test
    public void unknownEntityIsUnresolvedListingTheIndex() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofFqn("app.demo.dao.entity.Missing.pay"), "X");
        assertEquals(RenameResolution.State.UNRESOLVED, r.state(), r.detail());
        assertTrue(r.detail().contains("2 entities"), r.detail());
    }

    @Test
    public void unknownPropIsUnresolvedListingProps() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofFqn("app.demo.dao.entity.ErpDemoEmployee.missing"), "X");
        assertEquals(RenameResolution.State.UNRESOLVED, r.state(), r.detail());
        assertTrue(r.detail().contains("birthDate"), r.detail());
        assertTrue(r.detail().contains("gen-migration"),
                "the code-channel hint rides the detail: " + r.detail());
    }

    @Test
    public void existingNewNameIsAConflict() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofFqn("app.demo.dao.entity.ErpDemoEmployee.birthDate"),
                "paymentDate");
        assertEquals(RenameResolution.State.CONFLICT, r.state(), r.detail());
        assertTrue(r.fileRewrites().isEmpty());
    }

    @Test
    public void generatedAndTargetSurfacesAreNeverRewritten() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofFqn("app.demo.dao.entity.ErpDemoEmployee.paymentDate"),
                "payDate");
        for (FileRewrite rewrite : r.fileRewrites()) {
            assertFalse(OrmDeclarationIndex.isGeneratedPath(rewrite.path()),
                    "no generated surface enters the rewrite set: " + rewrite.path());
        }
    }

    @Test
    public void byteLevelApplyMatchesThePlannedSpans() {
        RenameResolution r = adapter().renameResolution(index(),
                SymbolTarget.ofFqn("app.demo.dao.entity.ErpDemoEmployee.paymentDate"),
                "payDate");
        assertTrue(r.symbolIntact(), r.detail());
        FileRewrite viewRewrite = rewriteOf(r.fileRewrites(), "/m/pages/ErpDemo.view.xml");
        String rewritten = OrmXmlAttributeSpans.applySpans(VIEW,
                viewRewrite.spans().stream().map(io.nop.refactor.core.symbol.RenameSpan::range)
                        .toList(),
                "payDate");
        assertTrue(rewritten.contains("payDate"), rewritten);
        assertFalse(rewritten.contains("paymentDate"), rewritten);
        assertTrue(rewritten.contains("birthDate"), "the sibling prop is untouched");
    }

    @Test
    public void otherEntityWithSamePropTokensIsOverCoverageHonest() {
        // adjudication 5's honest over-coverage: a same-named token in another
        // entity's file face is also a hit — the report lists it file:span
        SymbolResolverAdapter.DeclarationIndex idx = adapter().buildIndex(List.of(
                new SourceFile("/m/a.orm.xml", ORM),
                new SourceFile("/m/other.view.xml",
                        "<view><col id=\"paymentDate\"/></view>")));
        RenameResolution r = adapter().renameResolution(idx,
                SymbolTarget.ofFqn("app.demo.dao.entity.ErpDemoEmployee.paymentDate"),
                "payDate");
        assertEquals(2, r.fileRewrites().size(), r.detail());
    }

    private static FileRewrite rewriteOf(List<FileRewrite> rewrites, String path) {
        return rewrites.stream().filter(rewrite -> rewrite.path().equals(path))
                .findFirst().orElseThrow();
    }

    private static final java.nio.charset.Charset UTF8 =
            java.nio.charset.StandardCharsets.UTF_8;

    private static String slice(String source, SourceRange span) {
        byte[] bytes = source.getBytes(UTF8);
        return new String(bytes, span.startByte(), span.length(), UTF8);
    }

    private static int byteIndexOf(String source, String needle) {
        byte[] bytes = source.getBytes(UTF8);
        byte[] target = needle.getBytes(UTF8);
        for (int i = 0; i + target.length <= bytes.length; i++) {
            boolean hit = true;
            for (int j = 0; j < target.length; j++) {
                if (bytes[i + j] != target[j]) {
                    hit = false;
                    break;
                }
            }
            if (hit) {
                return i;
            }
        }
        throw new AssertionError("needle not found: " + needle);
    }
}
