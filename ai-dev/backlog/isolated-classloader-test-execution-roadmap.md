# 隔离 ClassLoader 测试执行引擎接入路线图（plan 2723 GO 后续）

> Status: active（plan 2723 闭审 audit-2723 accepted，G4 裁定 **GO（受条件约束）**；探针与平台隔离开关已落地 commit bea260e403）
> 依据: ai-dev/plans/2723-classloader-test-isolation-probe.md（G1/G2/G3 实测 + G4 裁定与前置条件）

## 已完成基座（plan 2723）

- `IsolatedConfigContext` / `ConfigPropertyAccess` + 四处配置读取面 opt-in 接管（`AbstractConfigProvider`/`SimpleConfigProvider`/`CoreInitialization`/`SysPropertyConfigSourceLoader` + `EnvConfigSourceLoader`/`ConfigStarter`），缺省零变化。
- 可复现探针 `_tmp/2723-probe/run-probes.sh`：G1 双隔离 loader 卸载 6/6（1 轮 GC）+ DriverManager 同 loader deregister 零残留；G3 两 loader 并行跑真实 `NopJunitExtension` 测试类时钟/配置/IoC/H2 mem 全隔离，4 轮连跑 PASS。
- 平台回归：nop-config 62/0/0、nop-api-core 229/0/0、nop-core 643/0/0(2 skip)、nop-autotest-junit 2/0/0。

## Work Items

- [ ] WI1 前置闭环（audit-2723 F2/F3/F4 + G4 条件）：① hash 键纳入 `@NopTestProperty`/`@NopTestConfig` 静态注解值（消除 D2 与 G4 条件 2 口径张力）；② `CoreInitialization.getBootstrapLocation()` 隔离态 env 回落口补上下文视图（F3）；③ 单 loader Metaspace 实测核定池上限 + 池满 LRU G1 destroy（F4）；④ 全局默认（TimeZone/Locale/System.out/Security）并行互斥策略落地；⑤ JUnit Launcher 与 junit-jupiter 6.1.3 对齐；⑥ H2 连接须在 loader 内发起；⑦ 进程级资源（文件锁/端口/tmpdir/相对 H2 路径）按 hash 前缀化并自动清理（Owner: plan 2723 G4 裁定节；deps: 无）
- [ ] WI2 隔离 loader 池调度器：按有序 classpath+资源 hash 复用/失配丢弃，执行全程 TCCL 非空指向当前 loader，destroy 契约（同 loader deregister DriverManager + 清栈 + 恢复全局面）标准化；与 nop-ib `JUnitWorkerPool` 的并存或替换策略裁定（Owner: WI1）
- [ ] WI3 接入 nop-ib 执行引擎与真实语料基准：双轨对比（进程 worker pool vs loader 池），记录墙钟/Metaspace 峰值/隔离违规计数；erp 宿主 9 service 模块 + app-erp-all 实测，达标后切换默认（Owner: WI2；deps: WI1）
