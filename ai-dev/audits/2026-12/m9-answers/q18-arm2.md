Q18: Nop 平台的单元测试基类（JunitAutoTestCase）提供哪些能力？
Answer:
`JunitAutoTestCase extends AutoTestCase`（nop-autotest/nop-autotest-junit/src/main/java/io/nop/autotest/junit/JunitAutoTestCase.java:30），提供：
- JUnit5 扩展接线：`init(TestInfo)` / `destroy(ExtensionContext)` 生命周期钩子，`getTestMethod()`、`configExecutionMode()`、`getCaseDataPath()` 定位用例数据目录（JunitAutoTestCase.java:35-142）。
- 用例数据读写：`input(fileName, resultType)` 从 case 目录读 delta JSON 并转目标类型；`output(fileName, result)` 把结果写为输出快照（nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/core/AutoTestCase.java:300-322）。
- 快照对比/回归：autotest 支持从 snapshot 恢复数据并做 snapshot check（AutoTestCase.java:171、245），`checkEquals(ErrorCode, fileName, expected, value)` 结构化断言失败（JunitAutoTestCase.java:142）。
ToolCalls: 2
