# 2641 WI16 外部 analysis-store 适配器（CodeGraph v2 JSON → 统一图导入）

> Plan Status: draft
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI16（M5）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §7（WI16–17 外部仓导入，另行设计文档：analysis-store JSON → 本图节点/边映射）
> Related: 依赖 WI8（2617 completed）；WI17（blob 对齐）为其下游

## Purpose

把外部分析仓（cobol-simulator CodeGraph v2 / FactStore）的 JSON 事实仓导入统一图：
节点/边/provenance/gaps 保留；resolved 边进入路径查询（findTracePath/getTraceImpact），gap 边（resolved=false）仅经 getGraphGaps 披露（审查 (a)）。

## Current Baseline

（2026-12-19 live 核对）

- **外部依赖事实**：cobol-simulator 仓不在本 worktree；CodeGraph v2 JSON 以其文档化形态
  （nodes[]/edges[]/provenance/gaps，每边含 source/target/type/provenance）为契约输入——
  本 plan 以合成样例 JSON 固化映射，真实仓对接属外部仓侧迭代。
- 统一图承载：`NopResourceDependency` 行（indexId/fromPath/toPath/edgeType/deltaLayer/
  layerPriority/moduleId/resolved/heuristic/extractorId/version）——导入边可完整映射：
  `extractorId="cobol-import-v1"`（provenance 可追溯）、`deltaLayer="external"`（设计 §跨领域
  裁定：Delta 层归属一等属性，外部事实独立成层不与 Base 混叠）、resolved 按导入边 provenance。
- 唯一键 `(indexId,fromPath,toPath,edgeType,deltaLayer)`：外部边 toPath 冲突由 edgeType
  （`COBOL_REF` 等前缀映射）+ deltaLayer=external 隔离，不与平台内边碰撞。
- gaps 保留：导入 JSON 的 gaps 段 → resolved=false + heuristic=false 的导入边（诚实信封），
  由既有 getGraphGaps 直接可见。
- 导入器注册惯例：service 层 impl + beans.xml（先例 app-service.beans.xml）；无既有外部仓
  导入器。

## Goals

- `ExternalAnalysisStoreImporter.importStore(indexId, jsonPath)`（service 内部 API + BizOp
  `importExternalStore`）：解析 CodeGraph v2 JSON（nodes/edges/provenance/gaps）→
  NopResourceDependency 行（edgeType 映射 `COBOL_<TYPE>` 大写、deltaLayer=external、
  extractorId=cobol-import-v1、moduleId 按路径首段规则复用 resolveModuleId）；幂等（重复导入
  按唯一键去重，先清后写同 source 前缀）；edge 数上限 fail-fast（复用 ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED 纪律）。
- 查询面贯通：导入后 findTracePath/getGraphGaps 可见外部边（JUnit 端到端）。
- 设计文档：`ai-dev/design/nop-deep-analysis/external-store-import-design.md`（映射表 + 契约）。

## Non-Goals

- 反向导出（本图 → CodeGraph v2）；cobol 专有语义（段落/字段 COPY 深度映射）——首版一律
  COBOL_<原type> 直映射；外部仓对接验证（外部仓不可得，以合成样例 + JSON Schema 校验为界）；
  WI17 blob 对齐（另行 plan/裁定）。

## Scope

### In Scope

- nop-code-service：`ExternalAnalysisStoreImporter` + BizOp + beans.xml + JUnit（导入/幂等/包络/gaps 联端/findTracePath 贯通）。
- 测试样例：`src/test/resources/cobol-sample/cobol-graph.json`（nodes/edges/gaps 合成样例，字段按映射表；edgeType 值长度受列精度约束）。
- 设计文档落 `ai-dev/design/nop-deep-analysis/`。

### Out Of Scope

- 真实 cobol 仓连接；增量导入（首版全量替换 source 前缀边）；UI。

## Execution Plan

### Phase 1 - 导入器 + 端到端贯通

Status: planned
Targets: `ExternalAnalysisStoreImporter`（新）、BizModel 扩展、beans.xml、JUnit、设计文档

- Item Types: `Feature`

- [ ] 映射表设计文档（先行）：nodes[].id→fromPath 节点命名（`cobol://<program>/<name>`）、edges[].type→`COBOL_<TYPE>`、provenance→extractorId 后缀、gaps→resolved=false、sourceSystem→deltaLayer=external 统一
- [ ] `importExternalStore(indexId, jsonPath)` **@BizAction**（@Auth admin，审查 (b)）：读 VFS/文件 JSON → 解析（未知字段忽略、缺 edges 数组 fail-fast 新错误码 ERR_CODE_IMPORT_FORMAT）→ 幂等替换 deleteByQuery（extractorId eq "cobol-import-v1"，审查 (c)）后全量写；去重按 5 列唯一键、extractorId 固定（审查 (d)）；行数上限 fail-fast 复用 nop.code.resource-index.max-edges 配置键（审查 (e)）
- [ ] JUnit：(a) 合成样例导入后 findTracePath 跨外部边可达；(b) getGraphGaps 含导入 gaps（resolved=false）；(c) 重复导入幂等（行数不翻倍）；(d) 缺 edges 格式 fail-fast；(e) 超上限 fail-fast；(f) deltaLayer=external 不混叠平台内层
- [ ] **接线验证**：导入边经 ResourceGraphBuilder 进入 findTracePath 图（DAO→图→查询链路）
- [ ] **无静默跳过**：格式错/越界抛错
- [ ] Owner doc：nop-code.md WI16 段 + design 文档
- [ ] `ai-dev/logs/` 对应日期条目已更新

Exit Criteria:

- [ ] 测试 (a)–(f) 全绿，既有测试零回退
- [ ] 设计文档与映射表落 `ai-dev/design/nop-deep-analysis/`
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [ ] 端到端：导入→统一图→findTracePath/gaps 贯通（JUnit）
- [ ] focused verification：新增测试全绿 + 既有测试零回退
- [ ] 无静默降级；外部层 deltaLayer=external 不混叠
- [ ] Owner docs 已同步（nop-code.md + design）
- [ ] 独立子 agent closure-audit 已完成并记录证据
- [ ] Anti-Hollow Check：importer 被 BizOp 运行时调用；导入边被 ResourceGraphBuilder 消费
- [ ] nop-ib `check`/`test` 通过（nop-code-service）
- [ ] `check-doc-links --strict` exit 0
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Non-Blocking Follow-ups

- 真实 cobol 仓样例校验（外部仓可得后）；增量导入；UI 提示来源层。

## Optional Sections

（暂无）
