package io.nop.commons.functional;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * plan 2598 Phase 5 回归：{@code chain(List)} 对 >2 元素列表曾无限递归重建自身
 * （StackOverflowError，biz-defaults nopGraphQLOperationInvoker 第三槽位首次触发）。
 */
class TestChainedAsyncFunctionInvoker {

    static class TagInvoker implements IAsyncFunctionInvoker {
        final String tag;

        TagInvoker(String tag) {
            this.tag = tag;
        }

        @Override
        public <R, T> CompletionStage<T> invokeAsync(Function<R, CompletionStage<T>> task, R request) {
            StringBuilder sb = (StringBuilder) request;
            sb.append(tag).append('|');
            return task.apply(request);
        }
    }

    @Test
    void testChainThreeElementsNoStackOverflow() {
        IAsyncFunctionInvoker invoker = ChainedAsyncFunctionInvoker.chain(List.of(
                new TagInvoker("a"), new TagInvoker("b"), new TagInvoker("c")));
        StringBuilder sb = new StringBuilder();
        invoker.invokeAsync(r -> CompletableFuture.completedFuture(r), sb).toCompletableFuture().join();
        assertEquals("a|b|c|", sb.toString());
    }

    @Test
    void testChainFiveElements() {
        IAsyncFunctionInvoker invoker = ChainedAsyncFunctionInvoker.chain(List.of(
                new TagInvoker("1"), new TagInvoker("2"), new TagInvoker("3"),
                new TagInvoker("4"), new TagInvoker("5")));
        StringBuilder sb = new StringBuilder();
        invoker.invokeAsync(r -> CompletableFuture.completedFuture(r), sb).toCompletableFuture().join();
        assertEquals("1|2|3|4|5|", sb.toString());
    }
}
