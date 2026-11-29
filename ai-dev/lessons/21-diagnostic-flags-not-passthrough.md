# 21: 诊断开关的三层不穿透 — 常驻服务 / 子 JVM / test-jar 各有一道墙

> Date: 2026-11-29
> Severity: Medium — 不影响产品正确性，但会反复浪费诊断轮次（本会话三次踩坑，每次各烧掉一轮 multi-JVM 运行）

## 场景

nop-stream graph-ir WI6 恢复收敛专项需要给 multi-JVM gated 测试打开诊断开关（`-Dnop.stream.cep.input-trace=true`）并保留集群工件。同一类"开关送不进去"的墙连撞三次：

1. **常驻构建服务不透传 -D**：nop-ib 是 HTTP 常驻守护，`ib-run` 客户端与排队请求都不透传 -D 系统属性——fixture 再生成（`-Dnop.stream.test.fixture.regenerate=true`）与 multi-JVM 门（`-Dnop.stream.test.multi-jvm.enabled=true`）第一次全部静默跳过（assumeTrue/skip，无失败痕迹）。
2. **环境变量只进客户端进程**：改传环境变量同样无效——变量只到达 ib-run 客户端，守护进程 fork 的 surefire JVM 继承的是守护进程环境。
3. **子 JVM 不继承父系统属性**：MiniStreamCluster 用 `java -cp … Main` 直接 spawn TM 子 JVM——测试 JVM 里 `-D` 设的属性不会出现在子 JVM；且 fraud 示例模块经 **~/.m2 的 runtime test-jar** 加载 harness 类，改动 MiniStreamCluster 后不 `mvnw install -pl runtime` 就永远跑旧代码（与 11-27 日志的 .m2 陈旧 SNAPSHOT 假红同源）。

## 处置（沉淀为永久机制）

1. **marker 文件**：gated 门同时接受 module 根下显式 marker 文件（`MULTI_JVM_GATE` / `REGENERATE`），`ExecutionCondition`/assumeTrue 三通道判定（-D ∨ env ∨ marker）。marker 是唯一能穿过常驻服务的显式开关。
2. **属性前缀透传**：`MiniStreamCluster.buildJavaCommand` 把父 JVM 的 `nop.stream.*` 系统属性逐个 `-D` 复制进子 JVM 命令（只放行前缀，不泄漏无关属性）。
3. **改 harness 后必须 reinstall**：跨模块 test-jar 消费方（fraud example 用 runtime 的 MiniStreamCluster）在 harness 改动后必须 `mvnw install -DskipTests -pl <harness模块>`，否则跑的是 ~/.m2 旧 jar。

## 教训

1. **诊断开关的送达路径与诊断对象执行路径必须同链路核实**：开关在哪个 JVM 被读取（测试 JVM / fork JVM / 子 JVM / 常驻守护），每个边界都是一道墙；"本地 -D 跑过"不等于开关真的生效。
2. **静默跳过类门（assumeTrue / EnabledIf）失败无痕迹**：gated 测试被跳过时套件全绿——"全绿"必须与"gated 场景确实执行了"的证据（工件/日志）对账。
3. 优先把显式开关做成**仓内可见的产物**（marker 文件随 git status 暴露、环境变量在 README 政策中记录），而不是依赖进程属性传递。
