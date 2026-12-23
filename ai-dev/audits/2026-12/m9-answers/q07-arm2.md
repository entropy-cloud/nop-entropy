Q7: workflow 的 transition 如何配置 condition？
Answer:
transition 定义在 action 或 step 上，声明执行后的流向：子元素 `<to-step stepName="xxx"/>`、`<to-end/>`、`<to-empty/>` 或仅属性（docs-for-ai/02-core-guides/workflow-configuration.md:263-285）。
分支条件通过 `splitType` 控制：`and`（所有满足条件的分支都执行）与 `or`（只执行第一个满足条件的分支）（workflow-configuration.md:285 行附近属性表）。
三态语义：含 to-step 创建目标步骤；含 to-end 结束工作流；仅有 appState 属性时只改状态不导航。步骤级 transition 用 `onAppStates` 属性在步骤 appState 变化时自动触发（workflow-configuration.md:287-297，示例 `<transition onAppStates="agree"><to-step stepName="next"/></transition>`）。
ToolCalls: 2
