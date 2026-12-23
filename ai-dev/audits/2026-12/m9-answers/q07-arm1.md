Q7: workflow 的 transition 如何配置 condition？
Answer:
1. wf.xdef 定义 `WfTransitionToModel`：`<xdef:define xdef:name="WfTransitionToModel" caseValue="string" order="!int=0" label="string">` 其子节点 `<when>xpl-predicate</when>` 即条件，使用 XPL 谓词表达式（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/wf/wf.xdef:101-103）。
2. `@order transition-to节点的执行顺序。当splitType=or的时候，如果排在前面的节点如果满足条件，就不会检查排在后面的节点`（同文件:99）。
3. 各类 transition（to-step / to-end / to-assigned 等）都引用 WfTransitionToModel，故均支持 `<when>`（同文件:151-162）。
4. 实例（conditional-branch 示例）：`<transition onAppStates="agree" splitType="or"><to-step stepName="manager-approval" order="1"><when><gt name="wfVars.leaveDays" value="${3}"/></when></to-step>...`，按 leaveDays 是否 >3 选分支（nop-wf/nop-wf-service/src/main/resources/_vfs/nop/wf/examples/conditional-branch/v1.xwf:22-33）。
5. step 上的 action 也支持 `<when>xpl-predicate</when>` 控制可用性（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/wf/wf.xdef:131）。
ToolCalls: 6
