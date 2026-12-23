Q18: Nop 平台的单元测试基类（JunitAutoTestCase）提供哪些能力？
Answer:
1. `JunitAutoTestCase extends AutoTestCase`（JUnit5），提供测试容器 + 快照录制/校验能力（nop-autotest/nop-autotest-junit/src/main/java/io/nop/autotest/junit/JunitAutoTestCase.java:30）。
2. 快照机制：把输入/输出录制到 `_cases/` 目录并在后续运行自动比对（docs-for-ai/02-core-guides/testing.md:11,31,435）。
3. 行为由类级 `@NopTestConfig` 控制：localDb=true 强制 H2 内存库、sqlInput 自动执行 input SQL、tableInit 插入 CSV 数据、saveOutput 录制开关、checkOutput 校验开关（docs-for-ai/02-core-guides/testing.md:105-110）。
4. 方法级 `@EnableSnapshot` 可单方法重录（saveOutput=true）或跳过校验（checkOutput=false）；全局禁用用 `nop.autotest.disable-snapshot=true`（docs-for-ai/02-core-guides/testing.md:122-129）。
5. 自动提供用例数据路径 `getCaseDataPath(TestInfo)` 与结果比对 `checkEquals(ErrorCode, fileName, expected, value)`（nop-autotest/nop-autotest-junit/src/main/java/io/nop/autotest/junit/JunitAutoTestCase.java:134,142）。
6. 无需快照的普通容器+DB 测试用 JunitBaseTestCase（docs-for-ai/02-core-guides/testing.md:29-34）。
ToolCalls: 4
