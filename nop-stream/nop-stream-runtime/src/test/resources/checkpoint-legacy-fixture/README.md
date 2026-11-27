# checkpoint-legacy-fixture — 跨版本格式钉（WI10, plan 2426）

本目录是「旧版本代码写出」的 checkpoint 存储树快照（`storage/<jobId>/<pipelineId>/*.epoch`
manifest + checkpoint 数据），由 `TestLegacyCheckpointFixtureRestore` 在每次测试中经
manifest-first auto-restore 消费，钉住路线图 WI10 硬约束：**存储格式 / 序列化字节 /
epoch manifest 结构零变更——存量 checkpoint 必须能被新代码 restore**。

## 再生政策（Regeneration Policy）

- **本 fixture 是格式钉，只能显式有意再生**。默认测试套件永不再生。
- 再生方式：删除本目录下的 `storage/` 后，运行
  `mvnw test -pl nop-stream/nop-stream-runtime -Dtest=TestLegacyCheckpointFixtureGenerator -Dnop.stream.test.fixture.regenerate=true`
  （生成器拒绝覆盖已存在的 fixture——先删后生，强制这个动作是显式的）。
- **只有当存储格式合法演进时才允许再生**，且必须同步：
  1. `ai-dev/design/nop-stream/checkpoint-design.md` 的格式契约节（版本号/字段）；
  2. 结构重构 roadmap 或后继 roadmap 的格式演进条目；
  3. 提交说明中记录新旧格式差异与兼容窗口。
- 生成管线：`fixture-source-job`，40 元素限速 source → keyBy(%2) → reduce → 2PC sink，
  interval 150ms / timeout 30s / maxRetained 5 / local 存储。恢复边界（最新数据 checkpoint）
  随生成时刻的 epoch 边界漂移，属设计内——恢复测试钉的是结构不变量与格式可解析性，
  不钉恢复点的绝对值。

## 内容

- `storage/` — LocalFileCheckpointStorage 布局：`storage/<jobId>/<pipelineId>/<epochId>.epoch`
  （manifest）与同族 checkpoint 数据文件。

## 2026-11-27 再生记录（WI4/WI6 身份迁移，graph-ir roadmap）

本 fixture 于 WI6 S-E2 收敛期显式再生。存储序列化格式零变更——变化仅是 epoch manifest
的 taskSnapshots 顶点键：旧 fixture 以 legacy 生成链名（`vertex-<hash>`）为键，IR 驱动
执行路径以 IR node id（`paced-source`/`Reduce` 等语义名）为键（WI4 身份契约 #7：IR
顶点键即 node id）。兼容窗口：SerDe v1 双读保留，旧 manifest 仍可反序列化，但恢复
顶点匹配按当前执行面键空间进行——旧键空间 fixture 与 IR 面不再可配（WI4 迁移清单
裁定的身份切换，非格式破坏）。另：生成器 gated source 的批后等待循环补了邮箱排水
（心跳哨兵），与 singlePass 形态一致——阻塞式等待会令 barrier 无法注入（2026-11-27
实测死锁）。

## 2026-11-28 再生记录（WI4 身份无关性收口，graph-ir roadmap）

本 fixture 于 WI4 重开契约收口期再次显式再生。存储序列化格式仍零变更——变化两类：
1. hashFaceVersion ir-fp-2 → ir-fp-4（ir-fp-3 patterns/结构参数投影 + ir-fp-4 join
   键表达式入 join 结构白名单，CLASSIFICATION_VERSION=2）；
2. IR 节点身份改为「基名 + 上游节点 id 血缘」确定性派生（WI4 身份插入无关性契约），
   顶点键与 IR 指纹随之变化。再生开关扩展：除 `-Dnop.stream.test.fixture.regenerate=true`
   外支持等价环境变量与 `REGENERATE` marker 文件（nop-ib 常驻服务不透传 -D/环境变量）。
