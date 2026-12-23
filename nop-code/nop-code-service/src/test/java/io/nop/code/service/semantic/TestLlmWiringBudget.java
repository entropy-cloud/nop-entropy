package io.nop.code.service.semantic;

import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.IChatService;
import io.nop.code.core.graph.CallGraph;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.semantic.ISemanticEdgeExtractor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N7.1 G1-b (plan 44)：LLM 语义提取器生产装配 focused tests——预算封顶与
 * requiresLlm 授权语义（与 ProjectAnalyzer 的 llmSemanticEnabled 门配套）。
 * 使用 fake IChatService（不依赖真实 LLM）。
 */
public class TestLlmWiringBudget {

    private static SymbolTable symbols(int n) {
        SymbolTable table = new SymbolTable();
        for (int i = 0; i < n; i++) {
            CodeSymbol s = new CodeSymbol();
            s.setId("demo.S" + i);
            s.setQualifiedName("demo.S" + i);
            s.setName("S" + i);
            s.setKind(CodeSymbolKind.CLASS);
            s.setLanguage("java");
            table.add(s);
        }
        return table;
    }

    @Test
    void testBudgetCapsExtractorCalls() {
        AtomicInteger chatCalls = new AtomicInteger();
        IChatService fake = new IChatService() {
            @Override
            public java.util.concurrent.CompletionStage<ChatResponse> callAsync(
                    ChatRequest request, io.nop.api.core.util.ICancelToken cancelToken) {
                chatCalls.incrementAndGet();
                return java.util.concurrent.CompletableFuture.completedFuture(new ChatResponse());
            }

            @Override
            public java.util.concurrent.Flow.Publisher<io.nop.ai.api.chat.stream.ChatStreamChunk> callStream(
                    ChatRequest request, io.nop.api.core.util.ICancelToken token) {
                chatCalls.incrementAndGet();
                return subscriber -> { };
            }
        };
        // 预算 = 首批估算量（symbols(4)*100=400）：首批可用，次批被封顶
        LlmEdgeBudget budget = new LlmEdgeBudget(400);
        LlmSemanticEdgeExtractor extractor = new LlmSemanticEdgeExtractor(
                fake, budget, new LlmEdgeCache(), 0.7, 5);
        extractor.extract(symbols(4), new CallGraph());
        int afterFirst = chatCalls.get();
        assertTrue(afterFirst > 0, "first run should attempt LLM calls within budget");
        // 预算耗尽后第二次运行不得再消费 LLM 调用
        extractor.extract(symbols(4), new CallGraph());
        assertEquals(afterFirst, chatCalls.get(),
                "exhausted budget must cap further LLM calls");
    }

    @Test
    void testExtractorDeclaresLlmRequirement() {
        LlmSemanticEdgeExtractor extractor = new LlmSemanticEdgeExtractor(
                new IChatService() {
                    @Override
                    public java.util.concurrent.CompletionStage<ChatResponse> callAsync(
                            ChatRequest request, io.nop.api.core.util.ICancelToken cancelToken) {
                        return java.util.concurrent.CompletableFuture.completedFuture(new ChatResponse());
                    }

                    @Override
                    public java.util.concurrent.Flow.Publisher<io.nop.ai.api.chat.stream.ChatStreamChunk> callStream(
                            ChatRequest request, io.nop.api.core.util.ICancelToken token) {
                        return subscriber -> { };
                    }
                }, new LlmEdgeBudget(1), new LlmEdgeCache(), 0.7, 5);
        assertTrue(extractor.requiresLlm(),
                "extractor must declare requiresLlm=true (gated by llmSemanticEnabled)");
        // ISemanticEdgeExtractor 契约：requiresLlm 提取器仅在授权位开启时被
        // runSemanticExtractors 调用（ProjectAnalyzer 集成见 plan 44 接线验证）
        for (ISemanticEdgeExtractor e : List.of(extractor)) {
            assertTrue(e.requiresLlm());
        }
    }
}
