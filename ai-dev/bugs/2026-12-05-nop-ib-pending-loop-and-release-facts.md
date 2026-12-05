# nop-ib 双缺陷：pending-impact 恢复死循环 + nop-rg-core release 事实错记

> Date: 2026-12-05 · Status: fixed（同日修复，含回归测试） · Severity: high（工具链不可用级）
> 发现场景：devtools-fullstack-fusion roadmap 执行会话（2603-2608）验证期间，`ib-run` 传入
> pom.xml 路径后全部后续命令失败。

## 现象

1. `ib-run check --paths <module>/pom.xml` → `pom-change: cold path re-export` 委派成功（exit 0），
   此后**所有**命令报 `pending compile recovery remains incomplete after pre-compile`，
   仅 `model refresh` 可临时复位。
2. 作用域扩开时 `generated sources missing for module nop-antlr4-tool` 无法自愈（对该模块自身的
   `compile` 委派同样失败）；ib 原生 javac 对 nop-rg-core 报 FFM preview 错误，而直接
   `./mvnw -pl nop-tools/nop-rg/nop-rg-core compile` BUILD SUCCESS（effective release=22）。

## 根因

### 缺陷① pending 死循环
`IncrementalCompileExecutor.writePendingModules()` 在原生编译启动前持久化 intent
（`recordMavenIntent` 在 cold-path/whole-module Maven 委派前写入全 reactor 闭包）；
`clearPendingModules()` 只在**原生**编译成功传播路径执行。计划级 Maven 委派
（CompileCommand fallback / TestCommand 全 reactor recovery fallback）成功返回后
pending 文件无人清除 → `pendingRecovery` 恒真 → 每轮 pre-compile 后 gate
（TestCommand:312）恒失败 → 死循环。

### 缺陷② release 事实错记
`EffectivePomParser.compilerExecFrom` 只读 plugin config 的 `<release>/<source>/<target>`，
忽略 **effective `maven.compiler.release` 属性**（nop-rg 父 pom 用其把 22 钉过根 pom 的
source/target 21；maven-compiler-plugin 语义：release 属性设置时忽略 source/target）。
模型事实记成 source/target=21、release=null → facade 以 `--release 21` 原生编译 nop-rg-core
→ FFM（JEP 454，22 起正式）在 21 是 preview → 原生编译红；真 Maven 用 22 绿。

## 修复

- ① `IncrementalCompileExecutor.clearPendingCompileImpact(repoRoot)`（公开静态助手，absent-safe）
  + 两处成功委派后调用：CompileCommand fallback 分支（code==0）、TestCommand 全 reactor
  recovery fallback（exit OK）。语义依据 design 12 §2.4：成功委派 = 全 mvn parity，intent 已满足。
- ② EffectivePomParser：effective `maven.compiler.release` 属性填充 `exec.release`
  （显式 `<release>` config 仍优先；source/target 保留解析值，facade 以 release 优先）。

## 回归测试

- `TestPendingImpactClear`（4 测）：清既有/absent/无 .nop-ib 目录安全 + 语义 pin 注释。
- `TestEffectivePomParser.releasePropertyWinsOverSourceTarget`：属性 22 + 继承 source/target 21 →
  无显式 release 的 execution 得 release=22；显式 `<release>25</release>` 保持优先。
- nop-ib 全量 389/389 绿。

## 防复发

- 委派成功路径必须与执行器成功路径同等对待状态清理——新增 Maven 委派出口时先核 pending 语义。
- release 事实优先级：`<release>` config > `maven.compiler.release` 属性 > source/target。
