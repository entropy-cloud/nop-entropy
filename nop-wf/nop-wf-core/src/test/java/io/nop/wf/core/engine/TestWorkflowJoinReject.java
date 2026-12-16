package io.nop.wf.core.engine;

import io.nop.api.core.auth.IUserDelegateService;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.ServiceContextImpl;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.unittest.BaseTestCase;
import io.nop.wf.core.IWorkflow;
import io.nop.wf.core.IWorkflowStep;
import io.nop.wf.core.NopWfCoreConstants;
import io.nop.wf.core.impl.WorkflowManagerImpl;
import io.nop.wf.core.mock.InMemoryWfStore;
import io.nop.wf.core.mock.SimpleWfActorResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归钉（并发审计 Major-2）：and-join 步骤执行 reject 动作——doReject 在 runXpl 前已将
 * 自身迁移为 WAITING 并重激活上游（持久化完成），迁移段二次状态门若复检步骤状态维度
 * （isForWaiting 对 reject action 为 false）会误拒 → 驳回半途失败。
 * 修复契约：迁移段对 reject/withdraw 跳过步骤状态维度复检，保留 wf 挂起/终结维度。
 * 模型见 _vfs/nop/wf/test/engineJoinReject/v1.xwf。
 */
public class TestWorkflowJoinReject extends BaseTestCase {
    private WorkflowManagerImpl workflowManager;

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    public void setUp() {
        workflowManager = new WorkflowManagerImpl();

        WorkflowEngineImpl engine = new WorkflowEngineImpl();
        engine.setWfActorResolver(new SimpleWfActorResolver());
        engine.setUserDelegateService(new IUserDelegateService() {
            @Override
            public boolean canDelegate(String userId, String ownerId, String scope) {
                return false;
            }

            @Override
            public java.util.Set<String> getDelegateOwnerIds(String userId, String scope) {
                return java.util.Collections.emptySet();
            }
        });
        workflowManager.setWorkflowEngine(engine);
        workflowManager.setWorkflowStore(new InMemoryWfStore());
        workflowManager.init();
    }

    private IServiceContext ctx(String userId) {
        IServiceContext context = new ServiceContextImpl();
        context.getContext().setUserId(userId);
        return context;
    }

    private List<IWorkflowStep> stepsByName(IWorkflow wf, String stepName) {
        return wf.getSteps(true).stream()
                .filter(s -> s.getStepName().equals(stepName))
                .collect(Collectors.toList());
    }

    @Test
    public void testAndJoinReject_completesInsteadOfHalfFailing() {
        IWorkflow wf = workflowManager.newWorkflow("test/engineJoinReject", 1L);
        wf.start(null, ctx("0"));
        String wfId = wf.getWfId();

        // 发起：wf-start → u1/u2 → 完成双上游 → and-join j 激活
        IWorkflow started = workflowManager.getWorkflow(wfId);
        started.getStepById(stepsByName(started, "wf-start").get(0).getStepId())
                .invokeAction("go", null, ctx("0"));
        IWorkflow afterGo = workflowManager.getWorkflow(wfId);
        IWorkflowStep u1 = stepsByName(afterGo, "u1").get(0);
        IWorkflowStep u2 = stepsByName(afterGo, "u2").get(0);
        afterGo.getStepById(u1.getStepId()).invokeAction("ok1", null, ctx("1"));
        IWorkflow afterFirst = workflowManager.getWorkflow(wfId);
        IWorkflowStep u2b = stepsByName(afterFirst, "u2").stream()
                .filter(s -> !s.isHistory()).findFirst().orElseThrow(AssertionError::new);
        afterFirst.getStepById(u2b.getStepId()).invokeAction("ok2", null, ctx("2"));

        IWorkflow beforeReject = workflowManager.getWorkflow(wfId);
        IWorkflowStep j = stepsByName(beforeReject, "j").stream()
                .filter(s -> !s.isHistory()).findFirst().orElseThrow(AssertionError::new);

        // 修复前：doReject 已持久化（j → WAITING、上游重激活），迁移段状态门误拒抛
        // ERR_WF_NOT_ALLOW_ACTION_IN_CURRENT_STEP_STATUS，reject 半途失败
        j.invokeAction("_rejectAction", null, ctx("3"));

        IWorkflow after = workflowManager.getWorkflow(wfId);
        assertFalse(after.isEnded(), "reject 不应终结流程");

        // j 已完整退出（REJECTED 历史），不再滞留 WAITING 中间态
        IWorkflowStep jRecord = stepsByName(after, "j").stream()
                .filter(IWorkflowStep::isHistory).findFirst().orElseThrow(AssertionError::new);
        assertEquals(NopWfCoreConstants.WF_STEP_STATUS_REJECTED, jRecord.getRecord().getStatus());

        // 上游 u1/u2 被重激活，流程可继续推进到结束（驳回语义完整生效）
        assertNotNull(stepsByName(after, "u1").stream().filter(s -> !s.isHistory()).findFirst().orElse(null),
                "u1 应被重激活");
        assertNotNull(stepsByName(after, "u2").stream().filter(s -> !s.isHistory()).findFirst().orElse(null),
                "u2 应被重激活");

        IWorkflow resumed = workflowManager.getWorkflow(wfId);
        IWorkflowStep u1Again = stepsByName(resumed, "u1").stream()
                .filter(s -> !s.isHistory()).findFirst().orElseThrow(AssertionError::new);
        resumed.getStepById(u1Again.getStepId()).invokeAction("ok1", null, ctx("1"));
        IWorkflow resumed2 = workflowManager.getWorkflow(wfId);
        IWorkflowStep u2Again = stepsByName(resumed2, "u2").stream()
                .filter(s -> !s.isHistory()).findFirst().orElseThrow(AssertionError::new);
        resumed2.getStepById(u2Again.getStepId()).invokeAction("ok2", null, ctx("2"));
        IWorkflow afterResume = workflowManager.getWorkflow(wfId);
        IWorkflowStep jAgain = stepsByName(afterResume, "j").stream()
                .filter(s -> !s.isHistory()).findFirst().orElseThrow(AssertionError::new);
        afterResume.getStepById(jAgain.getStepId()).invokeAction("sp", null, ctx("3"));

        IWorkflow ended = workflowManager.getWorkflow(wfId);
        assertTrue(ended.isEnded(), "重走完成后流程应终结");
    }
}
