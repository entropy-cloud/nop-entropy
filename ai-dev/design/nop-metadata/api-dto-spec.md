# nop-metadata API DTO 规格文档

> Status: active contract spec
> Last Reviewed: 2026-07-19
> Source: `ai-dev/archived/plans/2026-07/2026-07-19-1250-3-nop-metadata-api-contract-and-engineering-conventions.md` Phase 1
> Related: audit `2026-07-19-1118-multi-audit-nop-metadata.md` (维度03-02)

## Purpose

为 nop-metadata BizModel 层 22+ 处返回 `Map<String, Object>` / `List<Map<String, Object>>` 的 `@BizQuery` / `@BizMutation` 方法定义强类型 `@DataBean` DTO 替代品。

## Design Decisions

- DTO 放在 `nop-metadata-api/.../dto/`（共享模块，dao 层 I*Biz 接口和 service 层 BizModel 均可引用；全部 31 个 `@DataBean` 位于 `io.nop.metadata.api.dto` 包，R3.8 移除 AggregationRowDTO 后）。
- 共享 DTO（如 `ErrorDTO` / `KeyValueDTO`）也放在 `nop-metadata-api/.../dto/`（统一定位）。
- 字段命名与原 Map key 完全一致，便于迁移期前后兼容对照。
- 每个方法均以 DTO 返回（无 Map overload 保留——全部方法仅 DTO 返回；`@DataBean` 注解由 `io.nop.api.core.annotations.data.DataBean` 提供）。

## DTO Field Specifications

### 1. 共享 DTO

#### `ErrorDTO`（放在 `nop-metadata-api/.../dto/`）
- `String code` — 错误码（如 `metadata.datasource-connect-failed`）
- `String message` — 错误摘要
- `String detail` — 上下文详情（可选）

#### `KeyValueDTO`（放在 `nop-metadata-api/.../dto/`）
- `String name`
- `String value`

### 2. Aggregation（来源：`NopMetaEntityBizModel.queryAggregation`）

#### `AggregationResultDTO`
- `List<Map<String, Object>> items` — 行结构为扁平 alias-key Map（measure/dimension 别名 → 值）

> 注：早期曾设计 `AggregationRowDTO`（嵌套 dimensions/measures），与执行器实际产出的扁平行结构不匹配，
> 全仓零引用，已于 MR3（P2-MA6.1-001）移除死 DTO。

### 3. Profiling（来源：`NopMetaEntityBizModel.profileEntity` / `NopMetaProfilingRuleBizModel.executeProfilingRule`）

#### `ProfileResultDTO`
- `String profilingResultId`
- `int columnCount`
- `List<ProfilingColumnStatsDTO> columns`
- `List<String> unavailable`
- `List<ErrorDTO> errors`

#### `ProfilingColumnStatsDTO`
- `String columnName`
- `Long rowCount`
- `Long nullCount`
- `Double nullRatio`
- `Object minValue`
- `Object maxValue`
- `Map<String, Object> extra`

### 4. Test Connection（来源：`NopMetaDataSourceBizModel.testConnection`）

#### `TestConnectionResultDTO`
- `boolean connected`
- `String databaseProductName`
- `String error`

### 5. Sync External Tables（来源：`NopMetaDataSourceBizModel.syncExternalTables`）

#### `SyncExternalTablesResultDTO`
- `int syncedTableCount`
- `List<ErrorDTO> errors`

### 6. Collect Catalog（来源：`NopMetaDataSourceBizModel.collectCatalog` / `collectCatalogForTable`）

#### `CollectCatalogResultDTO`
- `int tableCount`
- `List<CollectCatalogTableDTO> tables`
- `List<ErrorDTO> errors`

#### `CollectCatalogTableDTO`
- `String tableName`
- `String schema`
- `String entityKind`
- `Long rowCount`
- `Long sizeBytes`

### 7. SQL View（来源：`NopMetaEntityBizModel.createSqlView` / `previewSqlFields` / `resolveEntityFields`）

#### `CreateSqlViewResultDTO`
- `String metaEntityId`
- `String tableName`
- `String entityKind`
- `List<SqlViewFieldDTO> fields`

#### `PreviewSqlFieldsResultDTO`
- `List<SqlViewFieldDTO> fields`

#### `ResolveEntityFieldsResultDTO`
- `String entityKind`
- `List<ResolvedEntityFieldDTO> fields`

#### `SqlViewFieldDTO`
- `String name`
- `String alias`
- `String type`

#### `ResolvedEntityFieldDTO`
- `String name`
- `String sourceType`
- `String type`

### 8. Query Table Data（来源：`NopMetaEntityBizModel.queryData`）

#### `QueryEntityDataResultDTO`
- `String entityKind`
- `List<Map<String, Object>> items`（行数据；row schema 跟随表结构动态变化，保留 Map）

### 9. Join Data（来源：`NopMetaEntityBizModel.queryJoinData`）

#### `QueryJoinDataResultDTO`
- `List<Map<String, Object>> items`

### 10. Lineage Extract（来源：`NopMetaLineageEdgeBizModel.recordLineage` / `extractLineageFromSql` / `extractColumnLineageFromSql` / `extractMeasureLineage`）

#### `LineageRecordResultDTO`
- `int edgeCount`

#### `LineageExtractResultDTO`
- `String metaEntityId`
- `int edgeCount`
- `List<String> sourceEntitys`

### 11. Quality Rule Execution（来源：`NopMetaQualityRuleBizModel.executeQualityRule` / `executeQualityRulesForDataSource`）

#### `QualityRuleExecuteResultDTO`（`executeQualityRule` 返回）
- `String qualityResultId`
- `String status`
- `Object actualValue`
- `Object expectedValue`
- `String message`
- `Map<String, Object> details`

#### `QualityRulesForDataSourceResultDTO`
- `String dataSourceId`
- `int totalRuleCount`
- `int executedCount`
- `List<QualityRuleExecuteResultDTO> results`
- `List<ErrorDTO> errors`

#### `QualityRuleResultDTO`（仅作为 `CheckpointExecutionResultDTO.ruleResults` 元素，非 executeQualityRule 返回）
- `String qualityRuleId`
- `int resultCount`
- `int passCount`
- `int failCount`
- `List<ErrorDTO> errors`

### 12. Quality Checkpoint Execution（来源：`NopMetaQualityCheckpointBizModel.executeCheckpoint`）

#### `CheckpointExecutionResultDTO`
- `String checkpointId`
- `String runId`（R4.3 新增：本次执行批次 ID，UUID；每次执行唯一，幂等键载体）
- `int totalRuleCount`
- `int executedRuleCount`
- `List<QualityRuleResultDTO> ruleResults`
- `List<ErrorDTO> errors`

### 13. Quality Score（来源：`NopMetaQualityScoreBizModel.computeQualityScore`）

#### `QualityScoreResultDTO`
- `String scoreId`
- `String qualityScoreId`
- `double overallScore`
- `Map<String, Object> dimensionScores`
- `Map<String, Object> ruleSummary`
- `Map<String, Object> trend`

### 14. Contract Check（来源：`NopMetaDataContractBizModel.checkContract`）

#### `ContractCheckResultDTO`
- `Timestamp timestamp`
- `String status`
- `String message`
- `Map<String, Object> qualitySummary`
- `Map<String, Object> slaSummary`

### 15. Import ORM Models（来源：`NopMetaModuleBizModel.importOrmModels`）

#### `ImportOrmModelResultDTO`
- `String metaModuleId`
- `String moduleName`
- `boolean success`
- `String error`

## Method → DTO 映射表

| BizModel | Method | DTO |
|----------|--------|-----|
| NopMetaEntityBizModel | profileEntity | ProfileResultDTO |
| NopMetaEntityBizModel | createSqlView | CreateSqlViewResultDTO |
| NopMetaEntityBizModel | previewSqlFields | PreviewSqlFieldsResultDTO |
| NopMetaEntityBizModel | resolveEntityFields | ResolveEntityFieldsResultDTO |
| NopMetaEntityBizModel | queryData | QueryEntityDataResultDTO |
| NopMetaEntityBizModel | queryJoinData | QueryJoinDataResultDTO |
| NopMetaEntityBizModel | queryAggregation | AggregationResultDTO |
| NopMetaDataSourceBizModel | testConnection | TestConnectionResultDTO |
| NopMetaDataSourceBizModel | syncExternalTables | SyncExternalTablesResultDTO |
| NopMetaDataSourceBizModel | collectCatalog | CollectCatalogResultDTO |
| NopMetaDataSourceBizModel | collectCatalogForTable | CollectCatalogResultDTO |
| NopMetaLineageEdgeBizModel | recordLineage | LineageRecordResultDTO |
| NopMetaLineageEdgeBizModel | extractLineageFromSql | LineageExtractResultDTO |
| NopMetaLineageEdgeBizModel | extractColumnLineageFromSql | LineageExtractResultDTO |
| NopMetaLineageEdgeBizModel | extractMeasureLineage | LineageExtractResultDTO |
| NopMetaQualityRuleBizModel | executeQualityRule | QualityRuleExecuteResultDTO |
| NopMetaQualityRuleBizModel | executeQualityRulesForDataSource | QualityRulesForDataSourceResultDTO |
| NopMetaQualityCheckpointBizModel | executeCheckpoint | CheckpointExecutionResultDTO |
| NopMetaQualityScoreBizModel | computeQualityScore | QualityScoreResultDTO |
| NopMetaDataContractBizModel | checkContract | ContractCheckResultDTO |
| NopMetaProfilingRuleBizModel | executeProfilingRule | ProfileResultDTO |
| NopMetaModuleBizModel | importOrmModels | List&lt;ImportOrmModelResultDTO&gt; |

## Notes

- 所有 DTO 放在 `nop-metadata-api/.../dto/`（`io.nop.metadata.api.dto` 包），供 `nop-metadata-dao` 的 I*Biz 接口和 `nop-metadata-service` 的 BizModel 共同引用。
- `Map<String, Object>` 内部嵌套结构（如查询行数据 items）保留 Map，因为 schema 跟随物理表结构动态变化，强行引入 DTO 反而损失灵活性（这是 plan Non-Goals 中"50+ @SuppressWarnings 完整 DTO 化延后"的同一裁定）。
- 每个 BizModel 方法均以 DTO 返回（无 Map overload 保留）。方法以 `@BizQuery` / `@BizMutation` 直接暴露给 GraphQL（xbiz 自动生成 schema 时 DTO 字段就是 GraphQL field，前端可用 selection 下推）。
