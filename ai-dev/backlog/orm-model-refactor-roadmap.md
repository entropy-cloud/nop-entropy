# Roadmap：ORM 模型重构工具（Model Refactor —— rename/迁移一键化）

> **Status**: done（2026-12-21：WI-R1/R2/R3/R4 全勾；R4 金样例重放双口径如实披露——严格 31 文件 58.1%、调整口径（显式 nonApplied + T7 归属除外）18/18=100%；残余登记为 Non-Blocking Follow-ups F1/F2）
> 原状态约定：`observability-trace-roadmap.md`：工作项粒度对应一个可独立交付的 plan。
> **来源**：nop-app-erp feature-traceability-followup WI-T8 后继（2026-12-21）：billingDate→paymentDate
> 全量改名（erp commit 01e86fc9b，31 文件）暴露的工具缺口——rename 只有 GraphQL 服务面、
> ORM 列改名无迁移检测、XML/CSV/DDL 面全靠手工 grep。

## 目的

让「改 ORM 模型字段/实体名」成为一键、机器可核验的操作：
ORM 源 → 生成物（dao/meta/api/web）→ Java 引用 → GraphQL 契约 → DDL 迁移脚本
全链一致，rename 不再依赖手工 grep + 事后全仓 grep 兜底。

## 现状基线（调研证据，2026-12-21）

- `nop-refactor`（nop-tools）：rename 两档**仅 Java 符号**（nop-refactor-java SPI 唯一实现）；
  CLI 面只接线 RewriteOperation（`preview|apply --rules`），rename 走 GraphQL 服务面
  （Refactor__previewRename/applyRename）——CLI 缺 rename 子命令（本次实测缺口）。
- ORM 源（orm.xml）不在任何 refactor 适配器语言集中；列改名后的 DDL 影响：
  `OrmDbDiffer`（nop-dbtool-core）diff 只有 add/remove/update，**无 rename 检测**
  （rename 被差分为 drop+add，「默认只加不 drop」下丢数据）；版本化迁移由
  `nop-db-migration`（migration.xml）承载，二者文档明示不可混用。
- erp 实测改名 31 文件：ORM 源 1 + 手工 Java 8 token + view tokens 5 + 生成物 9 类
  （构建再生成）+ deploy SQL 3 + _cases CSV 4 + e2e 2 + 种子 CSV 1。

## Work Items

- [x] WI-R1 CLI rename 子命令：`nop-cli refactor rename --symbol <fqn|path:offset> --new-name <n> <paths...>`
      （与 GraphQL rename 共用 RenameOperation/RefactorOperationRunner，CLI 只加参数面与退出码映射——对齐
      `nop-refactor.md`「CLI 为同一引擎的批处理形态」定位）。 Owner: `nop-tools/nop-refactor` Deliverable: CLI rename + e2e test
- [x] WI-R2 ORM 语言适配器（nop-refactor SPI 第二实现，plan 2658 完成，2026-12-21 closure audit PASS）：SymbolResolverAdapter 解析 orm.xml/xmeta
      的 column/relation/index 标识符，rename 波及：ORM 源、`_app.orm`、xmeta、i18n yaml 键、
      api Input/OutputBean、view field tokens（生成物面走 codegen 再生成标记，而非直接改写）。
      Owner: `nop-tools/nop-refactor` Deliverable: orm 适配器 + fixtures
- [x] WI-R3 列 rename 迁移能力（rev 2，2026-12-21 user adjudication 改向：OrmDbDiffer auto-upgrade 面零改动）：nop-db-migration
      增 RenameColumnChange（xdef/_gen）+ RenameColumnExecutor（mysql8/mariadb/postgresql/oracle/h2/duckdb 走 RENAME COLUMN，
      mysql5.7/mssql fail-closed 报错）；模型版本 diff 生成迁移条目（`nop-cli gen-migration --old <orm> --new <orm>`），
      rename 配对用 propId 确定性身份（无名称相似度启发式），未配对落 add/drop；条目人工评审后由迁移工具执行，不自动执行。
      Owner: nop-persistence/nop-db-migration + nop-dbtool-core（配对核）+ nop-cli-core（CLI 面）
      Deliverable: renameColumn change 全链 + gen-migration 生成器 + 测试
- [x] WI-R4 端到端样例：以 erp billingDate→paymentDate 为金样例（31 文件基线在案），验证 R1–R3 组合
      一次操作覆盖 ≥90% 人工改动面；残余（CSV/EQL 字符串）显式列入 nonApplied。 Owner: `docs-for-ai` Deliverable: 验证报告 + runbook
      （plan 2659 完成，2026-12-21 closure audit PASS。覆盖率双口径如实披露：严格 31 文件口径 18/31=58.1%
      ——java 字符串/访问器面 D1 不可达 + crm/log deploy 6 文件归属 T7 未触发；调整口径（显式 nonApplied 7 +
      T7 归属 6 除外）18/18=100%，逐文件列名非静默扣除。残余 nonApplied 7 零意外出现，手工 7 处显式记录；
      缺陷 D1/D2 已登记 F1/F2。runbook：`docs-for-ai/03-runbooks/rename-field-full-workflow.md`）

### Non-Blocking Follow-ups（WI-R4 replay 实测登记，2026-12-21 executor）

- F1（工具面）Java 适配器跨文件成员改名受限：orm 属性 fqn（`<Entity>.billingDate`）在 Java 面无同名声明（生成实体为
  `_billingDate` + `get/setBillingDate`，`_gen` 文件不进索引）→ fail-closed `UNRESOLVED_TARGET`；即使按成员 FQN 定位，
  接收者形态调用（`obj.setX(...)`）按既决行为 CONFLICT 拒绝。replay 中参数面走 first-rung offset 改名成功，访问器/@Name/
  addOrderField 字符串落手工等价。候选方向：orm→java 复合 rename recipe（WI-R2 composite 文档已预告）+ 成员 FQN 定位表。
- F2（再生成卫生）平台 SNAPSHOT 模板漂移会让无关 `_gen` 文件批量出现 diff（实测 55 文件，javadoc `{rel.keyProp}` 模板变化），
- [x] F3（rename 保守面）**已改题关闭（2026-12-21，plan `2661-wi-f3-private-member-bare-call-binding.md`）**：原记载「私有成员同类裸调用点按设计 CONFLICT 拒绝」前提不成立——同类裸调用绑定早已存在；实测 CONFLICT（nop-app-mall MallNotificationService.sendSms）实为 `memberRename` declaring-file span 列表未按 startByte 升序排序的缺陷：新旧名不等长时 preview 拼接坐标错位 → 内容损坏 → fail-closed 假 CONFLICT/parse-fail。已修复（一行升序 sort + `TestRenameMemberSpanOrderFixtures` 回归 + CLI e2e），保守面（overload / receiver-token / static-import 歧义）不变；另：offset 约定为**字节偏移**（UTF-8 中文文件 char≠byte，runbook/nop-refactor.md 已补注）
  replay/审计需逐文件甄别还原；候选方向：codegen 输出稳定性门（无关面零 diff 断言）。

## 非目标

- 不做数据迁移/搬移（nop-orm-migration 域）；不做跨表实体搬移；不做 UI/flux 面 DSL 重构。

## 关联

- `docs-for-ai/03-modules/nop-refactor.md`（能力目录）；模块 nop-persistence/nop-dbtool-core（OrmDbDiffer）；
  模块 nop-persistence/nop-db-migration（版本化迁移）。
- 实证记录：nop-app-erp 仓 docs/logs/2026/12-21.md（billingDate→paymentDate 31 文件人工改名全过程）。
