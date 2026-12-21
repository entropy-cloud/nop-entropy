package io.nop.wf.core.store;

import io.nop.wf.core.mock.InMemoryWfStore;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-format-misc-06 回归：plan 2585 Phase 2 曾将 findDue/RemindActivatedSteps 的
 * 二元组游标 default 方法直接替换为三元组游标签名（破坏第三方 store 的源码/二进制兼容）。
 * 修复后旧签名保留为 @Deprecated default 委托（cursorStepId=null → 落到无游标全量语义）；
 * 本测试同时证明旧签名在接口上仍可编译调用（InMemoryWfStore 未覆盖旧签名，走 default）。
 */
public class TestIWorkflowStoreOverloadCompat {

    @Test
    @SuppressWarnings("deprecation")
    public void testTwoArgOverloadStillCallableAndDelegates() {
        IWorkflowStore store = new InMemoryWfStore();
        assertTrue(store.findDueActivatedSteps(10, new Timestamp(0)).isEmpty(),
                "2-arg default must delegate to the no-arg full-scan default");
        assertTrue(store.findRemindActivatedSteps(10, new Timestamp(0)).isEmpty());
    }
}
