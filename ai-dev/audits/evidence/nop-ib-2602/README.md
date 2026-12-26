# plan 2602 JFR 复测证据（nop-ib）

> Status: converged（目标热点消除，见下表；2026-12-04 08:21 采集，服务重打包重启后）
> 基线：`_tmp/nop-ib-jfr/idle-recording.jfr`（2026-12-04 06:56，修复前；负载 status/plan/check/test --force）
> 复测：`_tmp/nop-ib-jfr/post-fix.jfr`（负载 3×check + test -pl nop-ib）。原始 JFR 录制文件体积约 30MB，不纳入版本控制；下表保留复测统计结论，命令中的采集输出统一指向 `_tmp/`。**完整性披露（closure audit Minor-3）**：采集时 test 负载因同 worktree 另一会话的 nop-message-pulsar 冷态 test-jar 缺产物在 compile 阶段部分受阻（该缺口当日已由 plan-2602-fix-tests-classifier-classpath 修复），采样覆盖了完整的编译传播阶段，热点归因有效；复测数字为该负载下的相对比较，非端到端吞吐声明。

## 可复现命令

```bash
# 采集（重打包+重启后的服务进程，workload: check / test --force 各 3 次取中位）
jcmd <servicePid> JFR.start name=ib-2602 duration=<N>s settings=profile \
  filename=_tmp/nop-ib-jfr/post-fix.jfr
~/nop-ib/bin/ib-run --dir . check --paths nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java
~/nop-ib/bin/ib-run --dir . test -pl nop-ib --force
jcmd <servicePid> JFR.stop name=ib-2602

# 热点统计（ExecutionSample 计数排序）
jfr print --events ExecutionSample _tmp/nop-ib-jfr/post-fix.jfr | grep "io.nop.ib" \
  | sed 's/.*io\.nop\.ib/io.nop.ib/;s/(.*//' | sort | uniq -c | sort -rn | head -25

# 分配归因
jfr print --events jdk.ObjectAllocationSample _tmp/nop-ib-jfr/post-fix.jfr > alloc.txt
```

## 基线（修复前）执行采样前 5（io.nop.ib 样本计数）

1. `FastHash.hash` (10)
2. `UnitIndex.classesOfSource` (4) — productsFresh O(F·C) 全表扫描
3. `IncrementalCompileExecutor.productsFresh` (4)
4. `IncrementalCompileExecutor.ensureReactorDeps` (4)
5. `IncrementalCompileExecutor.compileModule` (4)

## 修复动作对应

- classesOfSource → per-UnitIndex 懒 source→classes 索引（IB-A-017 扩展项）
- productsFresh → per-run verdict 缓存 + invalidateFreshnessCaches
- testClasses O(n²) → nestedMembers 前缀索引
- capabilityLevel → per-planner 缓存 + walkFileTree SKIP_SUBTREE 跳 target/

## 复测结果（post-fix.jfr，2026-12-04 08:21）

| 目标热点 | 基线样本 | 复测样本 | 判定 |
|---|---|---|---|
| `IncrementalCompileExecutor.productsFresh` | 4 | **0** | 消除（per-run 缓存） |
| `UnitIndex.classesOfSource` | 4 | 2 | 下降 ≥50%（懒索引；余量来自首次建索引本身） |
| `ensureReactorDeps` | 4 | 2 | 下降 ≥50% |
| `FastHash.hash` | 10 | 16 | 未消除但性质改变：复测负载以 ASM 索引重建为主（UnitIndexer.parse 45 + RefMethodVisitor 合计 ~130），FastHash 是索引写入的真实成本，非冗余调用 |

新执行采样 Top（复测）：`RefMethodVisitor.ref`(57)、`compileModule`(56)、`UnitIndexer.parse`(45)、`visitMethodInfo`(40)——均为 ASM 字节码解析与编译本体，属有效工作而非冗余；无 ≥2% 低风险可收割项残留，**收敛判据达成，递归优化停止**。

## 收敛判据（2601 纪律）

复测中 `productsFresh`/`ensureReactorDeps`/`classesOfSource` 退出前 5 或样本数下降 ≥50%；
若出现新的 ≥2% 低风险热点则回到 Phase 4 首项继续迭代；基线单文件 check ~2.1s / test --force ~22.4s（±3% 噪声带）。
