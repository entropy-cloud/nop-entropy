# 分析产物证据锚协议（WI17：内容寻址证据层）

Status: active
Roadmap: `ai-dev/backlog/deep-analysis-roadmap.md` WI17
Related: `deep-nop-analysis-design.md` §4.4（指纹 manifest）、plan 2642

## 1. 决策

1. **锚 = manifestSha256**：证据清单的规范化序列化（排序键 + UTF-8 + 无空白）sha256 前 64 位。
   锚即内容寻址——同图必同锚，无需额外存储位。
2. **manifest payload**（canonical string，行式键值）：
   - `graphFingerprint`（WI10 全图指纹，可为 null）
   - `extractors`（WI10 提取器聚合）
   - 每个 `source` 行：extractorId + edgeCount + subHash（TreeMap 键序输出）
3. **subHash 载荷字段**：`fromPath / toPath / edgeType / deltaLayer / moduleId / resolved`，
   以 `\u0001` 连接、`\n` 分行——与 NopResourceDependency 5 列唯一键对齐并追加 moduleId/resolved，
   防"同 4 字段重复对删一而哈希不变"（plan 2642 审查 ①）。仅计 `resolved=true` 边
   （`load-failure` 等 resolved=false 事实不入 sources，经 `getGraphGaps` 披露）。
4. **空图**：graphFingerprint=null 时锚取 null-payload 常量哈希，不 fail。
5. **现算不落列**：manifest 经 `getEvidenceManifest(indexId)` 现算（幂等），无 orm 列变更。

## 2. 三态判定（外部锚点消费方实现）

| 态 | 判定 |
|---|---|
| absent | 消费方无本 index 的锚记录 |
| matched | 消费方锚 == 当前 manifestSha256 |
| stale | 消费方锚 != 当前 manifestSha256（图已漂移，需重导） |

## 3. 责任边界

- 本仓（nop-entropy）：提供 `getEvidenceManifest` 查询面与协议语义（本文件）。
- nop-app-kms（独立产品仓，不在本 worktree——见 `docs-for-ai/03-modules/nop-credential.md:18`
  命名澄清）：按本协议消费锚，实现 blob 存储侧登记/校验（successor ownership，
  `ai-dev/backlog/deep-analysis-roadmap.md` WI17 Deferred 已裁定）。

拒绝方案：在 nop-entropy 内实现 kms 客户端（越仓代写，外部仓迭代即失配）；manifest 落新增
orm 列（存储冗余，锚即内容寻址）。
