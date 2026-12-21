package io.nop.refactor.java;

import io.nop.refactor.core.symbol.RenameResolution;
import io.nop.refactor.core.symbol.RenameSpan;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SourceFile;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SymbolTarget;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The plan 2661 WI-F3 span-order regression census: the member face's
 * declaring-file rewrite set used to be constructed declaration-first and
 * per-kind ascending — non-monotone in both directions — while the preview
 * splice only trusts ascending spans. Any unequal-length newName corrupted
 * the preview and the rename failed closed (CONFLICT or preview parse
 * failure). These fixtures lock the ascending-sort fix on the mall-shaped
 * private-method face (CJK content pins the byte→char mapping), the FIELD
 * adversarial ordering face, and every pre-existing conservative face
 * (overload clause (a), same-package receiver-token clause (b), sibling
 * static-import ambiguity) in the unequal-length combination.
 */
class TestRenameMemberSpanOrderFixtures {

    private static final JavaSymbolResolverAdapter ADAPTER = new JavaSymbolResolverAdapter();

    private static long byteAt(String content, String marker) {
        return content.substring(0, content.indexOf(marker))
                .getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * The Fixer landing semantics (nop-lint-core fix/Fixer.java:73): spans
     * sorted ascending on startByte, applied from the tail backwards. The
     * planned content must be the exact per-occurrence rename — no overlap,
     * no residue, correct even across multi-byte content.
     */
    private static String plannedContent(String original,
                                         List<RenameSpan> spans) {
        List<RenameSpan> sorted = new ArrayList<>(spans);
        sorted.sort(Comparator.comparingInt(s -> (int) s.range().startByte()));
        StringBuilder content = new StringBuilder(original);
        for (int i = sorted.size() - 1; i >= 0; i--) {
            RenameSpan span = sorted.get(i);
            int startChar = charIndexAt(original, (int) span.range().startByte());
            int endChar = charIndexAt(original, (int) span.range().endByte());
            content.replace(startChar, endChar, span.replacement());
        }
        return content.toString();
    }

    private static int charIndexAt(String content, int byteOffset) {
        int bytes = 0;
        int chars = 0;
        int i = 0;
        while (i < content.length() && bytes < byteOffset) {
            int cp = content.codePointAt(i);
            bytes += content.substring(i, i + Character.charCount(cp))
                    .getBytes(StandardCharsets.UTF_8).length;
            chars += Character.charCount(cp);
            i += Character.charCount(cp);
        }
        return chars;
    }

    private static final String MALL_SERVICE = """
            package a;

            // 短信通知服务（中文注释锁定多字节字节偏移面）
            public class MallNotificationService {
                private boolean smsEnabled;

                // 发送短信：同类裸调用点若干
                private void sendSms(String phone) {
                    recordLog("发送短信至 " + phone);
                }

                private void recordLog(String msg) {
                }

                public void onOrderPaid() {
                    if (smsEnabled) {
                        sendSms("13800000000");
                    }
                }

                public void onOrderShipped() {
                    sendSms("13900000000");
                }

                public void onRefundApproved() {
                    this.sendSms("13700000000");
                }
            }
            """;

    private RenameResolution renameMall(List<SourceFile> module, String newName) {
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);
        return ADAPTER.renameResolution(index, SymbolTarget.ofOffset("a/MallNotificationService.java",
                byteAt(MALL_SERVICE, "void sendSms") + 5), newName);
    }

    @Test
    void mallShapePrivateMethodUnequalLengthResolvesWithExactContent() {
        List<SourceFile> module = List.of(new SourceFile(
                "a/MallNotificationService.java", MALL_SERVICE));

        // 不等长新名（sendSms → dispatchSms）：曾经假阳性 CONFLICT 的缺陷面
        RenameResolution resolution = renameMall(module, "dispatchSms");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());
        // declaration + 3 bare call sites (one this.-scoped) = 4 rewrites
        assertEquals(4, resolution.fileRewrites().get(0).spans().size(),
                resolution.detail());

        String planned = plannedContent(MALL_SERVICE,
                resolution.fileRewrites().get(0).spans());
        assertEquals(MALL_SERVICE.replace("sendSms", "dispatchSms"), planned,
                "every occurrence renamed exactly once, CJK content intact");
    }

    @Test
    void mallShapeCallsBeforeDeclarationUnequalLengthResolves() {
        // Correction A 的红面（approver f3-approval-1）：调用点物理上先于
        // 声明时，span 列表 = [声明(大偏移), 调用点(升序小偏移)] → 双向
        // 非单调，未排序时 splice 坐标错位，preview 损坏。
        String source = """
                package a;

                public class CallsFirst {
                    public void onOrderPaid() {
                        sendSms("13800000000");
                    }

                    public void onOrderShipped() {
                        sendSms("13900000000");
                    }

                    // 私有发送短信声明在后
                    private void sendSms(String phone) {
                    }
                }
                """;
        List<SourceFile> module = List.of(new SourceFile("a/CallsFirst.java",
                source));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/CallsFirst.java",
                        byteAt(source, "void sendSms") + 5),
                "dispatchSms");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());
        assertEquals(3, resolution.fileRewrites().get(0).spans().size(),
                resolution.detail());
        String planned = plannedContent(source,
                resolution.fileRewrites().get(0).spans());
        assertEquals(source.replace("sendSms", "dispatchSms"), planned);
    }

    @Test
    void mallShapeSameLengthStillResolves() {
        List<SourceFile> module = List.of(new SourceFile(
                "a/MallNotificationService.java", MALL_SERVICE));

        RenameResolution resolution = renameMall(module, "sendFax");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());
        String planned = plannedContent(MALL_SERVICE,
                resolution.fileRewrites().get(0).spans());
        assertEquals(MALL_SERVICE.replace("sendSms", "sendFax"), planned,
                "the equal-length face stays exact");
    }

    @Test
    void mallShapePublicMethodUnequalLengthResolvesToo() {
        // 行为锁：现有绑定可见性盲。若有人日后按 F3 旧文案加 private-only 门，
        // 同 shape 的 public 成员不得被误伤。
        String source = MALL_SERVICE.replace("private void sendSms",
                "public void sendSms");
        List<SourceFile> module = List.of(new SourceFile(
                "a/MallNotificationService.java", source));

        RenameResolution resolution = ADAPTER.renameResolution(
                ADAPTER.buildIndex(module),
                SymbolTarget.ofOffset("a/MallNotificationService.java",
                        byteAt(source, "void sendSms") + 5),
                "dispatchSms");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());
        String planned = plannedContent(source,
                resolution.fileRewrites().get(0).spans());
        assertEquals(source.replace("sendSms", "dispatchSms"), planned);
    }

    private static final String FIELD_HOLDER = """
            package a;

            // 余额字段：this.f 访问与裸 NameExpr 混用
            public class FieldHolder {
                private int balance;

                public int read() {
                    return balance;
                }

                public void add(int delta) {
                    balance = balance + delta;
                    this.balance = this.balance + delta;
                }
            }
            """;

    @Test
    void fieldVariantUnequalLengthResolvesWithExactContent() {
        List<SourceFile> module = List.of(new SourceFile("a/FieldHolder.java",
                FIELD_HOLDER));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/FieldHolder.java",
                        byteAt(FIELD_HOLDER, "int balance") + 4),
                "accountBalance");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());

        String planned = plannedContent(FIELD_HOLDER,
                resolution.fileRewrites().get(0).spans());
        assertEquals(FIELD_HOLDER.replace("balance", "accountBalance"), planned,
                "this.f tails and bare NameExpr uses all renamed exactly");
    }

    @Test
    void fieldAdversarialOrderingThisAccessBeforeBareUseResolves() {
        // 对抗性排序面：this.f 的 FieldAccess span 在物理上位于裸 NameExpr
        // 之前——收集器先 append NameExpr 再 append FieldAccess，span 列表
        // 出现降序对，未排序时该 shape 优先暴露缺陷。
        String source = """
                package a;

                public class FieldHolder {
                    private int balance;

                    public void add(int delta) {
                        this.balance = this.balance + delta;
                        balance = balance + delta;
                    }
                }
                """;
        List<SourceFile> module = List.of(new SourceFile("a/FieldHolder.java",
                source));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/FieldHolder.java",
                        byteAt(source, "int balance") + 4),
                "accountBalance");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());
        String planned = plannedContent(source,
                resolution.fileRewrites().get(0).spans());
        assertEquals(source.replace("balance", "accountBalance"), planned);
    }

    @Test
    void staticImporterFieldUnequalLengthResolvesAcrossFiles() {
        List<SourceFile> module = List.of(
                new SourceFile("a/Holder.java", """
                        package a;

                        public class Holder {
                            public static final String PROP_NAME = "demo";
                        }
                        """),
                new SourceFile("b/Use.java", """
                        package b;

                        import static a.Holder.PROP_NAME;

                        public class Use {
                            String key() {
                                return PROP_NAME;
                            }
                        }
                        """));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/Holder.java",
                        byteAt(module.get(0).content(), "String PROP_NAME") + 7),
                "PROP_KEY");
        assertEquals(RenameResolution.State.RESOLVED, resolution.state(),
                resolution.detail());
        assertEquals(2, resolution.fileRewrites().size(),
                "declaring file + static-importer file both rewrite");

        for (var rewrite : resolution.fileRewrites()) {
            String original = rewrite.path().equals("a/Holder.java")
                    ? module.get(0).content() : module.get(1).content();
            String planned = plannedContent(original, rewrite.spans());
            assertEquals(original.replace("PROP_NAME", "PROP_KEY"), planned,
                    rewrite.path() + " lands the exact rename");
        }
    }

    @Test
    void overloadClauseAStillConflictsOnUnequalLength() {
        String source = """
                package a;

                public class Overloaded {
                    private void sendSms(String phone) {
                    }

                    private void sendSms(String phone, int retry) {
                    }

                    public void m() {
                        sendSms("1");
                        sendSms("2", 3);
                    }
                }
                """;
        List<SourceFile> module = List.of(new SourceFile("a/Overloaded.java",
                source));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/Overloaded.java",
                        byteAt(source, "void sendSms(String phone)") + 5),
                "dispatchSms");
        assertEquals(RenameResolution.State.CONFLICT, resolution.state(),
                "clause (a): the overload ambiguity must keep refusing: "
                        + resolution.detail());
    }

    @Test
    void receiverTokenClauseBStillConflictsOnUnequalLength() {
        List<SourceFile> module = List.of(
                new SourceFile("a/Util.java", """
                        package a;

                        public class Util {
                            public int helper() {
                                return helper();
                            }
                        }
                        """),
                new SourceFile("a/Bound.java", """
                        package a;

                        public class Bound {
                            void m(Util util) {
                                util.helper();
                            }
                        }
                        """));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/Util.java",
                        byteAt(module.get(0).content(), "int helper") + 4),
                "assist");
        assertEquals(RenameResolution.State.CONFLICT, resolution.state(),
                "clause (b): the bound file's receiver-shaped token must keep "
                        + "refusing: " + resolution.detail());
    }

    @Test
    void staticImportAmbiguityStillConflictsOnUnequalLength() {
        List<SourceFile> module = List.of(
                new SourceFile("a/Util.java", """
                        package a;

                        public class Util {
                            public static int limit() {
                                return 1;
                            }
                        }
                        """),
                new SourceFile("b/Use.java", """
                        package b;

                        import static a.Util.limit;
                        import static c.Other.limit;

                        public class Use {
                            int cap() {
                                return limit();
                            }
                        }
                        """),
                new SourceFile("c/Other.java", """
                        package c;

                        public class Other {
                            public static int limit() {
                                return 2;
                            }
                        }
                        """));
        SymbolResolverAdapter.DeclarationIndex index = ADAPTER.buildIndex(module);

        RenameResolution resolution = ADAPTER.renameResolution(index,
                SymbolTarget.ofOffset("a/Util.java",
                        byteAt(module.get(0).content(), "int limit") + 4),
                "cap");
        assertEquals(RenameResolution.State.CONFLICT, resolution.state(),
                "the ambiguous static-import face must keep refusing: "
                        + resolution.detail());
    }
}
